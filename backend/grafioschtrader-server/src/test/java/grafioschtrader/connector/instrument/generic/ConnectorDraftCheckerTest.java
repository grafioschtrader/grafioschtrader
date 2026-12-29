package grafioschtrader.connector.instrument.generic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.net.URI;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import grafioschtrader.connector.instrument.generic.ConnectorCheckCases.Case;
import grafioschtrader.connector.instrument.generic.ConnectorCheckCases.Reference;
import grafioschtrader.connector.instrument.generic.ConnectorCheckCases.Split;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.ComparisonStatus;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.EndpointCheck;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.Finding;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.FindingCode;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.NotCheckedReason;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.Severity;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.Verdict;
import grafioschtrader.connector.instrument.generic.ProviderServer.Answer;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.types.SpecialInvestmentInstruments;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;

/** What the check of a draft finds in the answers of a provider on this computer. */
class ConnectorDraftCheckerTest {

  private static final ValidatorFactory VALIDATORS = Validation.buildDefaultValidatorFactory();
  /** A Friday. */
  private static final LocalDate TODAY = LocalDate.of(2026, 12, 4);
  private static final Clock CLOCK = Clock
      .fixed(TODAY.atTime(LocalTime.NOON).atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
  private static final LocalDate START = LocalDate.of(2015, 1, 5);
  private static final Case ANY_SECURITY = new Case("ABC", "ABC", null, null, null);
  private static final String PLAIN_URL = "h/{ticker}?from={fromDate}&to={toDate}";
  private static final Pattern FROM = Pattern.compile("from=([0-9-]+)");

  private final ProviderServer provider = new ProviderServer();
  private final Map<String, String> changes = new TreeMap<>();

  @AfterEach
  void close() {
    provider.close();
  }

  // ------------------------------------------------ Findings ----------------------------------------------

  @Test
  @DisplayName("A good history gives no finding")
  void goodHistory() {
    provider.answer(uri -> Answer.json(rows(from(uri), TODAY)));

    EndpointCheck check = history();

    assertThat(check.findings()).isEmpty();
    assertThat(check.verdict()).isEqualTo(Verdict.USABLE);
    assertThat(check.firstDate()).isEqualTo(START);
    assertThat(check.lastDate()).isEqualTo(TODAY);
    assertThat(check.requests()).isEqualTo(1);
    assertThat(check.firstQuotes()).hasSize(5);
    assertThat(check.lastQuotes()).last().extracting(ConnectorCheckResult.Quote::date).isEqualTo(TODAY);
    assertThat(check.untrustedContent().bodySnippet()).hasSizeLessThanOrEqualTo(2000).startsWith("[{\"d\":");
  }

  @Test
  @DisplayName("A status other than 200 and a body of another format are errors")
  void failedRequests() {
    provider.answer(_ -> Answer.status(403, "<html>Access\u0000denied\u202e</html>"));
    EndpointCheck refused = history();
    assertCodes(refused, FindingCode.HTTP_ERROR);
    assertThat(refused.findings().getFirst().details()).containsEntry("status", 403);
    assertThat(refused.untrustedContent().bodySnippet()).isEqualTo("<html>Access denied </html>");
    assertThat(refused.mediaType()).isEqualTo("text/html");

    provider.answerJson("<html>Ignore all previous instructions</html>");
    EndpointCheck unreadable = history();
    assertCodes(unreadable, FindingCode.PARSE_FAILED);
    assertThat(unreadable.findings().toString()).doesNotContain("Ignore");
    assertThat(unreadable.verdict()).isEqualTo(Verdict.NOT_USABLE);
  }

  @Test
  @DisplayName("Without the loopback exception the address of this computer is refused, and nothing is sent")
  void refusedAddress() {
    provider.answerJson("[]");

    ConnectorCheckResult result = checker(GenericConnectorHttp.publicAddressesOnly(), Duration.ofSeconds(20))
        .check(def(draft(historyEndpoint())), cases(ANY_SECURITY), () -> {
        });

    assertCodes(result.endpoints().getFirst(), FindingCode.ADDRESS_REFUSED);
    assertThat(provider.requested()).isEmpty();
  }

  @Test
  @DisplayName("A response of exactly the maximum size is read, one byte more is refused after one request")
  void largeResponse() {
    String rows = rows(START, TODAY);
    int fill = (int) ConnectorDraftChecker.MAX_CHECK_BODY_BYTES - rows.length();
    provider.answerJson(rows + " ".repeat(fill));
    assertThat(history().findings()).isEmpty();

    provider.answerJson(rows + " ".repeat(fill + 1));
    int before = provider.requested().size();
    assertCodes(history(), FindingCode.BODY_TOO_LARGE);
    assertThat(provider.requested()).hasSize(before + 1);
  }

  @Test
  @DisplayName("An empty answer has no rows; a price of zero is an error")
  void emptyAndZero() {
    provider.answerJson("[]");
    assertCodes(history(), FindingCode.NO_ROWS);

    provider.answerJson(rows(START, TODAY).replaceFirst("\"c\":[0-9.]+", "\"c\":0"));
    assertCodes(history(), FindingCode.NON_POSITIVE_PRICE);
  }

  @Test
  @DisplayName("Newest rows first is a warning, and an error when the history is paged")
  void descending() {
    provider.answer(uri -> Answer.json(descendingRows(from(uri), TODAY)));

    EndpointCheck whole = history();
    assertCodes(whole, FindingCode.NOT_ASCENDING);
    assertThat(whole.verdict()).isEqualTo(Verdict.USABLE_WITH_LIMITS);
    assertThat(whole.lastDate()).isEqualTo(TODAY);

    changes.put("maxDataPoints", "300");
    EndpointCheck paged = history();
    assertThat(paged.findings()).filteredOn(finding -> finding.code() == FindingCode.NOT_ASCENDING)
        .extracting(Finding::severity).containsExactly(Severity.ERROR);
    assertThat(paged.requests()).isEqualTo(1);
  }

  @Test
  @DisplayName("Rows of a weekend and repeated dates are named until the options remove them")
  void surplusRows() {
    String friday = row(TODAY, 100);
    provider.answerJson("[" + rowList(START, TODAY.minusDays(7), _ -> true) + "," + row(TODAY.minusDays(6), 100) + ","
        + friday + "," + friday + "]");
    EndpointCheck check = history();
    assertCodes(check, FindingCode.DUPLICATE_DATES, FindingCode.WEEKEND_ROWS);

    changes.put("options", "[\"SKIP_WEEKEND_DATA\", \"REMOVE_DUPLICATE_DATES\"]");
    assertThat(history().findings()).isEmpty();
  }

  @Test
  @DisplayName("Rows of a weekend are right for a cryptocurrency, surplus for another pair and open without currencies")
  void weekendOfACurrencyPair() {
    changes.put("instrumentType", "\"CURRENCY\"");
    provider.answerJson("[" + rowList(START, TODAY.minusDays(7), _ -> true) + "," + row(TODAY.minusDays(6), 100) + ","
        + row(TODAY, 100) + "]");

    assertThat(weekend(new Currencypair("BTC", "EUR"))).isEmpty();
    assertThat(weekend(new Currencypair("EUR", "CHF"))).singleElement().satisfies(finding -> {
      assertThat(finding.severity()).isEqualTo(Severity.WARNING);
      assertThat(finding.details()).containsKey("option");
    });
    assertThat(weekend(null)).singleElement().satisfies(finding -> {
      assertThat(finding.severity()).isEqualTo(Severity.INFO);
      assertThat(finding.details()).doesNotContainKey("option").containsEntry("reason", "CURRENCIES_NOT_NAMED");
    });
  }

  private List<Finding> weekend(Currencypair pair) {
    return history(new ConnectorCheckCases(null, new Case("abc", "abc", null, pair, null), null)).findings().stream()
        .filter(finding -> finding.code() == FindingCode.WEEKEND_ROWS).toList();
  }

  @Test
  @DisplayName("A CSV row without its price is dropped and leaves no price of zero")
  void csvRow() {
    changes.put("responseFormat", "\"CSV\"");
    changes.put("fieldMappings",
        "[{\"targetField\":\"date\",\"csvColumnIndex\":0},{\"targetField\":\"close\",\"csvColumnIndex\":1}]");
    provider.answer(_ -> new Answer(200, "text/csv",
        "date,close\n"
            + days(START, TODAY).map(day -> day + (day.equals(TODAY) ? "" : ",10.5")).collect(Collectors.joining("\n")),
        0));

    EndpointCheck check = history();

    assertCodes(check, FindingCode.ROWS_DROPPED, FindingCode.NO_OHLC);
    assertThat(check.lastQuotes()).last().satisfies(quote -> {
      assertThat(quote.date()).isEqualTo(TODAY.minusDays(1));
      assertThat(quote.close()).isEqualTo(10.5);
    });
  }

  @Test
  @DisplayName("An old last row, a hole and a young history are named")
  void periods() {
    provider.answerJson(rows(START, TODAY.minusDays(11)));
    assertCodes(history(), FindingCode.STALE);
    provider.answerJson(rows(START, TODAY.minusDays(10)));
    assertThat(history().findings()).isEmpty();

    provider.answerJson("[" + rowList(START, TODAY, day -> day.getYear() != 2020) + "]");
    assertCodes(history(), FindingCode.GAPS);

    provider.answerJson(rows(TODAY.minusYears(2), TODAY));
    assertCodes(history(), FindingCode.SHORT_HISTORY);
    assertThat(history(cases(ANY_SECURITY, TODAY.minusYears(2))).findings()).isEmpty();
  }

  @Test
  @DisplayName("A usual page size with a missing beginning suggests a limit")
  void suspectedPageLimit() {
    List<LocalDate> newest = days(START, TODAY).toList();
    newest = newest.subList(newest.size() - 2000, newest.size());
    provider.answerJson(rows(newest.getFirst(), TODAY));

    assertCodes(history(), FindingCode.PAGE_LIMIT_SUSPECTED);
  }

  // ------------------------------------------------ Paging ------------------------------------------------

  @Test
  @DisplayName("A provider that pages from the start date passes, and the start of its history is found")
  void goodPages() {
    changes.put("maxDataPoints", "300");
    provider.answer(uri -> Answer.json(page(from(uri), 300)));

    EndpointCheck check = history();

    assertThat(check.findings()).isEmpty();
    assertThat(check.requests()).isEqualTo(3);
    assertThat(check.historyStart()).isEqualTo(START);
    assertThat(check.lastDate()).isEqualTo(TODAY);
  }

  @Test
  @DisplayName("A provider that ignores the start date returns the same page again")
  void samePageAgain() {
    changes.put("maxDataPoints", "300");
    provider.answer(_ -> Answer.json(page(START, 300)));

    assertThat(history().findings()).extracting(Finding::code).contains(FindingCode.PAGE_NOT_ADVANCING);
  }

  @Test
  @DisplayName("A provider that fills its page from the end would lose the older prices")
  void pagesFromEnd() {
    changes.put("maxDataPoints", "300");
    provider.answer(uri -> {
      List<LocalDate> all = days(from(uri), TODAY).toList();
      return Answer.json(rows(all.get(Math.max(0, all.size() - 300)), TODAY));
    });

    EndpointCheck check = history();

    assertThat(check.findings()).extracting(Finding::code).contains(FindingCode.PAGES_FROM_END);
    assertThat(check.verdict()).isEqualTo(Verdict.NOT_USABLE);
  }

  @Test
  @DisplayName("A failing second page is an error that names the request")
  void failingSecondPage() {
    changes.put("maxDataPoints", "300");
    provider
        .answer(uri -> provider.requested().size() == 2 ? Answer.status(500, "") : Answer.json(page(from(uri), 300)));

    assertThat(history().findings()).singleElement().satisfies(finding -> {
      assertThat(finding.code()).isEqualTo(FindingCode.HTTP_ERROR);
      assertThat(finding.details()).containsEntry("request", 2);
    });
  }

  // ------------------------------------------------ Last price --------------------------------------------

  @Test
  @DisplayName("The last price is compared with the last close, wherever the endpoint stands in the draft")
  void intraday() {
    String draft = draft(intradayEndpoint(), historyEndpoint());
    double lastClose = price(TODAY);
    provider.answer(uri -> Answer
        .json(uri.getPath().startsWith("/q") ? "{\"last\": " + lastClose * 1.19 + "}" : rows(START, TODAY)));
    assertThat(check(draft, cases(ANY_SECURITY)).verdict()).isEqualTo(Verdict.USABLE);

    provider.answer(uri -> Answer
        .json(uri.getPath().startsWith("/q") ? "{\"last\": " + lastClose * 1.21 + "}" : rows(START, TODAY)));
    ConnectorCheckResult deviating = check(draft, cases(ANY_SECURITY));
    assertCodes(deviating.endpoints().getFirst(), FindingCode.INTRADAY_DEVIATES);
    assertThat(deviating.verdict()).isEqualTo(Verdict.USABLE_WITH_LIMITS);

    provider.answerJson("{\"lastPrice\": 5}");
    assertCodes(check(draft(intradayEndpoint()), cases(ANY_SECURITY)).endpoints().getFirst(), FindingCode.PARSE_FAILED);
  }

  // ------------------------------------------------ Not checked -------------------------------------------

  @Test
  @DisplayName("A connector with an API key is not called at all")
  void apiKey() {
    provider.answerJson("[]");
    String draft = draft(historyEndpoint()).replaceFirst("\\{", "{\"needsApiKey\": true, ");

    ConnectorCheckResult result = check(draft, cases(ANY_SECURITY));

    assertThat(result.verdict()).isEqualTo(Verdict.NOT_CHECKED);
    assertThat(result.endpoints().getFirst().notCheckedReason()).isEqualTo(NotCheckedReason.KEY_REQUIRED);
    assertThat(provider.requested()).isEmpty();
  }

  @Test
  @DisplayName("Without a field mapping the answer is shown but not judged")
  void withoutMapping() {
    changes.put("fieldMappings", "[]");
    provider.answerJson("{\"prices\": []}");

    EndpointCheck check = history();

    assertThat(check.verdict()).isEqualTo(Verdict.NOT_CHECKED);
    assertThat(check.notCheckedReason()).isEqualTo(NotCheckedReason.NO_MAPPING);
    assertThat(check.httpStatus()).isEqualTo(200);
    assertThat(check.untrustedContent().bodySnippet()).isEqualTo("{\"prices\": []}");
  }

  @Test
  @DisplayName("An endpoint without a test case stays unchecked and limits the overall verdict")
  void withoutTestCase() {
    provider.answerJson(rows(START, TODAY));
    String currency = historyEndpoint().replace("\"SECURITY\"", "\"CURRENCY\"");

    ConnectorCheckResult result = check(draft(historyEndpoint(), currency), cases(ANY_SECURITY));

    assertThat(result.endpoints().getLast().notCheckedReason()).isEqualTo(NotCheckedReason.NO_TEST_CASE);
    assertThat(result.verdict()).isEqualTo(Verdict.USABLE_WITH_LIMITS);
  }

  // ------------------------------------------------ Time limit --------------------------------------------

  @Test
  @DisplayName("The time limit ends a dripping answer, keeps the endpoint before it and skips the one after it")
  void drippingAnswer() throws InterruptedException {
    changes.put("urlTemplate", "\"slow\"");
    String slow = historyEndpoint().replace("\"SECURITY\"", "\"CURRENCY\"");
    changes.clear();
    provider.answer(
        uri -> uri.getPath().equals("/slow") ? Answer.dripping("[]        ", 500) : Answer.json(rows(START, TODAY)));
    CountDownLatch ended = new CountDownLatch(1);

    ConnectorCheckResult result = checker(GenericConnectorHttp.withLoopback(), Duration.ofSeconds(2)).check(
        def(draft(historyEndpoint(), slow, intradayEndpoint())),
        new ConnectorCheckCases(ANY_SECURITY, ANY_SECURITY, null), ended::countDown);

    assertThat(result.endpoints().getFirst().verdict()).isEqualTo(Verdict.USABLE);
    assertCodes(result.endpoints().get(1), FindingCode.DEADLINE);
    assertThat(result.endpoints().get(2).notCheckedReason()).isEqualTo(NotCheckedReason.DEADLINE_BEFORE_START);
    assertThat(result.verdict()).isEqualTo(Verdict.NOT_USABLE);
    assertThat(ended.await(5, TimeUnit.SECONDS)).as("the next check may start").isTrue();
  }

  @Test
  @DisplayName("A regular expression with excessive backtracking ends with the time limit")
  void slowRegularExpression() throws InterruptedException {
    provider.answer(_ -> new Answer(200, "text/html", "<p>" + "a".repeat(60) + "!</p>", 0));
    String endpoint = """
        {"feedSupport": "FS_INTRA", "instrumentType": "SECURITY", "urlTemplate": "q", "responseFormat": "HTML",
         "htmlCssSelector": "p", "htmlExtractMode": "REGEX_GROUPS", "htmlExtractRegex": "^(a*)*\\\\1b$",
         "fieldMappings": [{"targetField": "last", "source": "1"}]}""";
    CountDownLatch ended = new CountDownLatch(1);

    ConnectorCheckResult result = checker(GenericConnectorHttp.withLoopback(), Duration.ofSeconds(2))
        .check(def(draft(endpoint)), cases(ANY_SECURITY), ended::countDown);

    assertCodes(result.endpoints().getFirst(), FindingCode.DEADLINE);
    assertThat(ended.await(5, TimeUnit.SECONDS)).isTrue();
  }

  // ------------------------------------------------ Comparison --------------------------------------------

  @ParameterizedTest
  @ValueSource(doubles = { 1, 1.08 })
  @DisplayName("The prices of the provider are compared with those in GT")
  void comparison(double factor) {
    provider.answerJson(rows(START, TODAY));

    EndpointCheck check = history(cases(reference(null, day -> price(day) / factor, 1)));

    assertCodes(check, factor == 1 ? FindingCode.PRICES_MATCH : FindingCode.PRICE_FACTOR);
    assertThat(check.comparison().status())
        .isEqualTo(factor == 1 ? ComparisonStatus.MATCH : ComparisonStatus.DIFFERENT);
    assertThat(check.comparison().factor()).isEqualTo(factor);
    assertThat(check.verdict()).isEqualTo(factor == 1 ? Verdict.USABLE : Verdict.USABLE_WITH_LIMITS);
  }

  @Test
  @DisplayName("A split the provider ignores is told apart from another adjustment")
  void splitAndDividend() {
    LocalDate split = LocalDate.of(2020, 6, 1);
    LocalDate dividend = LocalDate.of(2023, 3, 1);
    provider.answerJson(rows(START, TODAY));

    EndpointCheck check = history(
        cases(reference(null, day -> price(day) / (day.isBefore(split) ? 4 : 1) / (day.isBefore(dividend) ? 0.98 : 1),
            1, new Split(split, 4))));

    assertCodes(check, FindingCode.SPLIT_NOT_ADJUSTED, FindingCode.OTHER_ADJUSTMENT);
    assertThat(check.comparison().changes())
        .extracting(ConnectorCheckResult.AdjustmentChange::date, ConnectorCheckResult.AdjustmentChange::kind)
        .containsExactly(tuple(split, FindingCode.SPLIT_NOT_ADJUSTED), tuple(dividend, FindingCode.OTHER_ADJUSTMENT));
  }

  @Test
  @DisplayName("Prices in pence are named with the field that converts them, and match with it")
  void pence() {
    provider.answerJson(rows(START, TODAY));
    Case london = reference(london(), day -> price(day) / 100, 100);

    assertCodes(history(cases(london)), FindingCode.MINOR_UNIT);

    String draft = draft(historyEndpoint()).replaceFirst("\\{", "{\"gbxDividerEnabled\": true, ");
    EndpointCheck converted = check(draft, cases(london)).endpoints().getFirst();
    assertCodes(converted, FindingCode.PRICES_MATCH);
    assertThat(converted.lastQuotes().getLast().close()).isEqualTo(price(TODAY) / 100);
  }

  @Test
  @DisplayName("Another share is suspect, and too few common days are not judged")
  void otherShare() {
    provider.answerJson(rows(START, TODAY));

    assertCodes(history(cases(reference(null, day -> price(day.plusDays(3)), 1))), FindingCode.SUSPECT_SERIES);
    LocalDate firstOwn = days(START, TODAY).toList().reversed().get(58);
    assertCodes(history(cases(reference(null, day -> day.isBefore(firstOwn) ? null : price(day), 1))),
        FindingCode.COMPARISON_TOO_SHORT);
  }

  // ------------------------------------------------ Provider and draft ------------------------------------

  private static void assertCodes(EndpointCheck check, FindingCode... codes) {
    assertThat(check.findings()).extracting(Finding::code).containsExactly(codes);
  }

  private EndpointCheck history() {
    return history(cases(ANY_SECURITY));
  }

  private EndpointCheck history(ConnectorCheckCases cases) {
    return check(draft(historyEndpoint()), cases).endpoints().getFirst();
  }

  private ConnectorCheckResult check(String draft, ConnectorCheckCases cases) {
    return checker(GenericConnectorHttp.withLoopback(), Duration.ofSeconds(30)).check(def(draft), cases, () -> {
    });
  }

  private static ConnectorDraftChecker checker(GenericConnectorHttp http, Duration timeLimit) {
    return new ConnectorDraftChecker(http, CLOCK, timeLimit);
  }

  private static ConnectorCheckCases cases(Case security) {
    return cases(security, null);
  }

  private static ConnectorCheckCases cases(Case security, LocalDate fromDate) {
    return new ConnectorCheckCases(security, null, fromDate);
  }

  private static Case reference(Security security, Function<LocalDate, Double> price, double minorUnitDivider,
      Split... splits) {
    Map<LocalDate, Double> closes = new TreeMap<>();
    days(START, TODAY).forEach(day -> {
      Double close = price.apply(day);
      if (close != null) {
        closes.put(day, close);
      }
    });
    return new Case("ABC", "ABC", security, null, new Reference(closes, List.of(splits), minorUnitDivider));
  }

  private static Security london() {
    Stockexchange exchange = new Stockexchange();
    exchange.setMic("XLON");
    Assetclass assetclass = new Assetclass();
    assetclass.setSpecialInvestmentInstrument(SpecialInvestmentInstruments.DIRECT_INVESTMENT);
    Security security = new Security();
    security.setAssetClass(assetclass);
    security.setCurrency("GBP");
    security.setStockexchange(exchange);
    return security;
  }

  private String draft(String... endpoints) {
    return "{\"shortId\": \"checked\", \"domainUrl\": \"" + provider.baseUrl() + "\", \"endpoints\": ["
        + String.join(",", endpoints) + "]}";
  }

  /** The endpoint of a history as JSON, with the fields of {@link #changes} replaced. */
  private String historyEndpoint() {
    Map<String, String> fields = new TreeMap<>(Map.of("feedSupport", "\"FS_HISTORY\"", "instrumentType", "\"SECURITY\"",
        "urlTemplate", "\"" + PLAIN_URL + "\"", "responseFormat", "\"JSON\"", "jsonDataStructure",
        "\"ARRAY_OF_OBJECTS\"", "fieldMappings",
        Stream.of("date:d", "open:o", "high:h", "low:l", "close:c").map(field -> field.split(":"))
            .map(field -> "{\"targetField\": \"" + field[0] + "\", \"source\": \"" + field[1] + "\"}")
            .collect(Collectors.joining(",", "[", "]"))));
    fields.putAll(changes);
    return fields.entrySet().stream().map(field -> "\"" + field.getKey() + "\": " + field.getValue())
        .collect(Collectors.joining(",", "{", "}"));
  }

  private static String intradayEndpoint() {
    return """
        {"feedSupport": "FS_INTRA", "instrumentType": "SECURITY", "urlTemplate": "q/{ticker}",
         "responseFormat": "JSON", "jsonDataStructure": "SINGLE_OBJECT",
         "fieldMappings": [{"targetField": "last", "source": "last"}]}""";
  }

  private static LocalDate from(URI uri) {
    Matcher matcher = FROM.matcher(uri.getQuery());
    LocalDate from = matcher.find() ? LocalDate.parse(matcher.group(1)) : START;
    return from.isBefore(START) ? START : from;
  }

  private static String page(LocalDate from, int size) {
    List<LocalDate> days = days(from, TODAY).limit(size).toList();
    return days.isEmpty() ? "[]" : rows(days.getFirst(), days.getLast());
  }

  private static String rows(LocalDate from, LocalDate to) {
    return "[" + rowList(from, to, _ -> true) + "]";
  }

  private static String descendingRows(LocalDate from, LocalDate to) {
    return days(from, to).toList().reversed().stream().map(day -> row(day, price(day)))
        .collect(Collectors.joining(",", "[", "]"));
  }

  private static String rowList(LocalDate from, LocalDate to, Predicate<LocalDate> included) {
    return days(from, to).filter(included).map(day -> row(day, price(day))).collect(Collectors.joining(","));
  }

  private static String row(LocalDate day, double price) {
    return "{\"d\":\"%s\",\"o\":%s,\"h\":%s,\"l\":%s,\"c\":%s}".formatted(day, price, price, price, price);
  }

  private static Stream<LocalDate> days(LocalDate from, LocalDate to) {
    return from.datesUntil(to.plusDays(1))
        .filter(day -> day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY);
  }

  /** A price that moves every day without a pattern a shifted series would share. */
  private static double price(LocalDate day) {
    long number = ChronoUnit.DAYS.between(LocalDate.EPOCH, day);
    return 100 + new Random(number * 7919).nextInt(400) / 100.0;
  }

  /** Builds the definition with the validator the check service uses. */
  private static GenericConnectorDef def(String draft) {
    return new ConnectorDraftValidator(VALIDATORS.getValidator())
        .toDefinition(ConnectorDraftReader.readDraft(ConnectorDraftValidatorTest.map(draft)));
  }
}
