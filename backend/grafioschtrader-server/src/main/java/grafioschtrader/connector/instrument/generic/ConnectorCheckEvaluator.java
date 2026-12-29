package grafioschtrader.connector.instrument.generic;

import java.io.IOException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.net.ssl.SSLException;

import grafioschtrader.connector.instrument.generic.ConnectorCheckCases.Case;
import grafioschtrader.connector.instrument.generic.ConnectorCheckCases.Reference;
import grafioschtrader.connector.instrument.generic.ConnectorCheckCases.Split;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.AdjustmentChange;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.Comparison;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.ComparisonStatus;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.EndpointCheck;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.Finding;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.FindingCode;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.NotCheckedReason;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.Quote;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.Severity;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.UntrustedContent;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.Verdict;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.Feed;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.InstrumentType;
import grafioschtrader.connector.instrument.generic.ConnectorDraftChecker.EndpointRun;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.types.EndpointOption;

/** Judges what the requests of a check returned. It sends no request and reads no database. */
final class ConnectorCheckEvaluator {

  static final int MAX_SNIPPET_LENGTH = 2000;
  private static final int SHOWN_QUOTES = 5;
  private static final int SHOWN_CHANGES = 10;
  private static final int SHOWN_DATES = 5;
  /** Holidays rarely close an exchange for longer. */
  private static final int MAX_DAYS_WITHOUT_ROW = 10;
  private static final int SHORT_HISTORY_YEARS = 5;
  private static final double MISSING_OHLC_SHARE = 0.05;
  private static final double INTRADAY_DEVIATION = 0.2;
  private static final Set<Integer> USUAL_PAGE_SIZES = Set.of(100, 250, 500, 1000, 2000, 5000);
  private static final int MAX_DAYS_FROM_SPLIT = 5;
  private static final double FACTOR_TOLERANCE = 0.01;
  private static final Pattern MEDIA_TYPE = Pattern.compile("^\\s*([\\w.+-]{1,60}/[\\w.+-]{1,60})");

  private final GenericConnectorDef def;
  private final ConnectorCheckCases cases;
  private final LocalDate today;
  /** Last close per instrument type of the histories that can be trusted, for the last price. */
  private final Map<InstrumentType, Double> lastCloses = new EnumMap<>(InstrumentType.class);

  ConnectorCheckEvaluator(GenericConnectorDef def, ConnectorCheckCases cases, LocalDate today) {
    this.def = def;
    this.cases = cases;
    this.today = today;
  }

  /**
   * Judges all endpoints.
   *
   * @param runs   the endpoints that were called, in the order of the definition
   * @param cutOff whether the time limit ended the check during the last of them
   */
  ConnectorCheckResult evaluate(List<EndpointRun> runs, boolean cutOff) {
    Map<GenericConnectorEndpoint, EndpointCheck> checks = new HashMap<>();
    // The histories come first, because the last price is compared with their last close
    Comparator<GenericConnectorEndpoint> historyFirst = Comparator
        .comparing(endpoint -> !"FS_HISTORY".equals(endpoint.getFeedSupport()));
    for (GenericConnectorEndpoint endpoint : def.getEndpoints().stream().sorted(historyFirst).toList()) {
      EndpointRun run = runs.stream().filter(r -> r.endpoint() == endpoint).findFirst().orElse(null);
      boolean endpointCutOff = cutOff && run != null && run == runs.getLast();
      checks.put(endpoint, run == null ? notChecked(endpoint) : evaluate(run, endpointCutOff));
    }
    List<EndpointCheck> ordered = def.getEndpoints().stream().map(checks::get).toList();
    return new ConnectorCheckResult(overall(ordered), ordered);
  }

  private static Verdict overall(List<EndpointCheck> checks) {
    List<Verdict> verdicts = checks.stream().map(EndpointCheck::verdict).toList();
    if (verdicts.contains(Verdict.NOT_USABLE)) {
      return Verdict.NOT_USABLE;
    }
    if (verdicts.stream().allMatch(verdict -> verdict == Verdict.NOT_CHECKED)) {
      return Verdict.NOT_CHECKED;
    }
    return verdicts.stream().allMatch(verdict -> verdict == Verdict.USABLE) ? Verdict.USABLE
        : Verdict.USABLE_WITH_LIMITS;
  }

  private EndpointCheck notChecked(GenericConnectorEndpoint endpoint) {
    NotCheckedReason reason = def.isNeedsApiKey() ? NotCheckedReason.KEY_REQUIRED
        : cases.covers(endpoint) ? NotCheckedReason.DEADLINE_BEFORE_START : NotCheckedReason.NO_TEST_CASE;
    return new EndpointCheck(Feed.valueOf(endpoint.getFeedSupport()),
        InstrumentType.valueOf(endpoint.getInstrumentType()), Verdict.NOT_CHECKED, reason, null, null, null, null, null,
        null, null, null, null, null, null, null, null, null, null, List.of(), null, null);
  }

  private EndpointCheck evaluate(EndpointRun run, boolean cutOff) {
    GenericConnectorEndpoint endpoint = run.endpoint();
    InstrumentType type = InstrumentType.valueOf(endpoint.getInstrumentType());
    boolean history = "FS_HISTORY".equals(endpoint.getFeedSupport());
    boolean mapped = !endpoint.getFieldMappings().isEmpty();
    List<Finding> findings = new ArrayList<>();
    addFailures(run, findings);
    if (cutOff) {
      findings.add(FindingCode.DEADLINE.with());
    }
    List<Historyquote> rows = run.pages().stream().flatMap(page -> page.usable().stream()).toList();
    Comparison comparison = null;
    LocalDate historyStart = null;
    if (mapped && history) {
      historyStart = run.oldest().stream().map(ConnectorCheckEvaluator::earliest).filter(Objects::nonNull).findFirst()
          .orElse(null);
      comparison = Comparison.ofStatus(ComparisonStatus.NOT_REQUESTED, null);
      if (findings.isEmpty()) {
        comparison = evaluateHistory(run, rows, historyStart, findings);
      }
    } else if (mapped && findings.isEmpty()) {
      evaluateIntraday(run.pages().getFirst(), type, findings);
    }
    Verdict verdict = verdict(findings);
    NotCheckedReason reason = null;
    if (!mapped && verdict != Verdict.NOT_USABLE) {
      verdict = Verdict.NOT_CHECKED;
      reason = NotCheckedReason.NO_MAPPING;
    }
    return toCheck(run, verdict, reason, rows, historyStart, findings, comparison);
  }

  private static Verdict verdict(List<Finding> findings) {
    Set<Severity> severities = new HashSet<>();
    findings.forEach(finding -> severities.add(finding.severity()));
    return severities.contains(Severity.ERROR) ? Verdict.NOT_USABLE
        : severities.contains(Severity.WARNING) ? Verdict.USABLE_WITH_LIMITS : Verdict.USABLE;
  }

  private static EndpointCheck toCheck(EndpointRun run, Verdict verdict, NotCheckedReason reason,
      List<Historyquote> rows, LocalDate historyStart, List<Finding> findings, Comparison comparison) {
    GenericConnectorEndpoint endpoint = run.endpoint();
    boolean history = "FS_HISTORY".equals(endpoint.getFeedSupport());
    EndpointProbe first = run.pages().isEmpty() ? null : run.pages().getFirst();
    List<Quote> quotes = rows.stream().map(ConnectorCheckEvaluator::quote).toList();
    return new EndpointCheck(Feed.valueOf(endpoint.getFeedSupport()),
        InstrumentType.valueOf(endpoint.getInstrumentType()), verdict, reason, first == null ? null : host(first.url()),
        first == null ? null : first.finalHost(), first == null ? null : first.url(),
        first == null || first.status() == 0 ? null : first.status(), first == null ? null : mediaType(first),
        probes(run).mapToLong(EndpointProbe::durationMillis).sum(), (int) probes(run).count(),
        history ? run.pages().stream().mapToInt(page -> page.delivered().size()).sum() : null,
        history ? rows.size() : null, rows.stream().map(Historyquote::getDate).min(LocalDate::compareTo).orElse(null),
        rows.stream().map(Historyquote::getDate).max(LocalDate::compareTo).orElse(null), historyStart,
        quotes.isEmpty() ? null : quotes.subList(0, Math.min(SHOWN_QUOTES, quotes.size())),
        quotes.size() <= SHOWN_QUOTES ? null : quotes.subList(quotes.size() - SHOWN_QUOTES, quotes.size()),
        history || first == null || first.intraday().isEmpty() ? null : first.intraday(), findings, comparison,
        first == null || first.body() == null ? null : new UntrustedContent(snippet(first.body())));
  }

  private static Stream<EndpointProbe> probes(EndpointRun run) {
    return Stream.concat(run.pages().stream(), run.oldest().stream());
  }

  private static Quote quote(Historyquote row) {
    return new Quote(row.getDate(), row.getOpen(), row.getHigh(), row.getLow(), row.getClose(), row.getVolume());
  }

  private static String host(String url) {
    try {
      return url == null ? null : URI.create(url).getHost();
    } catch (IllegalArgumentException _) {
      return null;
    }
  }

  private static String mediaType(EndpointProbe probe) {
    Matcher matcher = MEDIA_TYPE.matcher(probe.contentType() == null ? "" : probe.contentType());
    return matcher.find() ? matcher.group(1) : null;
  }

  /** The start of the response without control and invisible formatting characters. */
  private static String snippet(String body) {
    String start = body.substring(0, Math.min(MAX_SNIPPET_LENGTH, body.length()));
    return start.replaceAll("[\\p{Cc}\\p{Cf}\\p{Cs}]+", " ").strip();
  }

  // ------------------------------------------------ Request and format ------------------------------------

  private static void addFailures(EndpointRun run, List<Finding> findings) {
    int number = 0;
    for (EndpointProbe probe : probes(run).toList()) {
      number++;
      Finding failure = failure(probe, probes(run).count() > 1 ? number : null);
      if (failure != null) {
        findings.add(failure);
      }
    }
  }

  /** The finding for a request that failed or whose response could not be read, null for a good one. */
  private static Finding failure(EndpointProbe probe, Integer number) {
    return switch (probe.failure()) {
    case null -> probe.status() == 200 ? null
        : FindingCode.HTTP_ERROR.with("request", number, "status", probe.status());
    case AddressRefusedException e -> FindingCode.ADDRESS_REFUSED.with("request", number, "reason", e.getMessage());
    case BodyTooLargeException _ -> FindingCode.BODY_TOO_LARGE.with("request", number, "maxBytes",
        ConnectorDraftChecker.MAX_CHECK_BODY_BYTES);
    case UnknownHostException _ -> FindingCode.HTTP_ERROR.with("request", number, "reason", "UNKNOWN_HOST");
    case HttpTimeoutException _ -> FindingCode.HTTP_ERROR.with("request", number, "reason", "TIMEOUT");
    // For example a certificate chain that browsers complete by themselves and Java does not
    case SSLException _ -> FindingCode.HTTP_ERROR.with("request", number, "reason", "CERTIFICATE_OR_TLS");
    case IOException _ -> FindingCode.HTTP_ERROR.with("request", number, "reason", "NO_CONNECTION");
    case Exception e -> FindingCode.PARSE_FAILED.with("request", number, "reason", ownMessage(e));
    };
  }

  /**
   * The message of an exception the connector itself throws, which names fields and paths of the draft. The exceptions
   * of the libraries, all of them subclasses, quote the response and are only named.
   */
  private static String ownMessage(Exception e) {
    boolean own = e.getClass() == IllegalArgumentException.class || e.getClass() == IllegalStateException.class
        || e.getClass() == RuntimeException.class || e.getClass() == UnsupportedOperationException.class;
    return own ? e.getMessage() : "Unreadable response: " + e.getClass().getSimpleName();
  }

  // ------------------------------------------------ History -----------------------------------------------

  private Comparison evaluateHistory(EndpointRun run, List<Historyquote> rows, LocalDate historyStart,
      List<Finding> findings) {
    GenericConnectorEndpoint endpoint = run.endpoint();
    List<Historyquote> delivered = run.pages().stream().flatMap(page -> page.delivered().stream()).toList();
    int dropped = run.pages().stream().mapToInt(EndpointProbe::droppedRows).sum();
    if (dropped > 0) {
      findings.add(FindingCode.ROWS_DROPPED.with("rows", dropped));
    }
    if (rows.isEmpty()) {
      findings.add(FindingCode.NO_ROWS.with("deliveredRows", delivered.size()));
      return Comparison.ofStatus(ComparisonStatus.NOT_REQUESTED, null);
    }
    addDeliveredFindings(endpoint, run, delivered, findings);
    addPageFindings(run, findings);
    addUsableFindings(run, rows, historyStart, findings);
    boolean stale = findings.stream().anyMatch(finding -> finding.code() == FindingCode.STALE);
    rows.stream().max(Comparator.comparing(Historyquote::getDate)).filter(row -> !stale && isPrice(row.getClose()))
        .ifPresent(row -> lastCloses.put(InstrumentType.valueOf(endpoint.getInstrumentType()), row.getClose()));
    Case testCase = cases.of(endpoint);
    return testCase.reference() == null ? Comparison.ofStatus(ComparisonStatus.NOT_REQUESTED, null)
        : compare(rows, testCase.reference(), "SECURITY".equals(endpoint.getInstrumentType()), findings);
  }

  private void addDeliveredFindings(GenericConnectorEndpoint endpoint, EndpointRun run, List<Historyquote> delivered,
      List<Finding> findings) {
    if (!run.pages().stream().allMatch(ConnectorCheckEvaluator::isAscending)) {
      findings
          .add(FindingCode.NOT_ASCENDING.with(endpoint.getMaxDataPoints() == null ? Severity.WARNING : Severity.ERROR,
              "firstRow", delivered.getFirst().getDate(), "lastRow", delivered.getLast().getDate()));
    }
    Set<EndpointOption> options = endpoint.getEndpointOptions();
    Set<LocalDate> seen = new HashSet<>();
    List<LocalDate> duplicates = run.pages().getFirst().delivered().stream().map(Historyquote::getDate)
        .filter(date -> !seen.add(date)).toList();
    if (!duplicates.isEmpty() && !options.contains(EndpointOption.REMOVE_DUPLICATE_DATES)) {
      findings.add(FindingCode.DUPLICATE_DATES.with("rows", duplicates.size(), "firstDate", duplicates.getFirst(),
          "option", EndpointOption.REMOVE_DUPLICATE_DATES));
    }
    long weekend = delivered.stream().map(row -> row.getDate().getDayOfWeek())
        .filter(day -> day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY).count();
    if (weekend > 0 && !options.contains(EndpointOption.SKIP_WEEKEND_DATA)) {
      addWeekendFinding(endpoint, weekend, findings);
    }
  }

  /**
   * Cryptocurrencies trade on weekends, so their rows belong to the history. Without both currencies of the test case
   * GT cannot tell, and advising to skip the rows could lose real prices.
   */
  private void addWeekendFinding(GenericConnectorEndpoint endpoint, long rows, List<Finding> findings) {
    Currencypair pair = cases.of(endpoint).currencyPair();
    if (pair == null && InstrumentType.CURRENCY.name().equals(endpoint.getInstrumentType())) {
      findings.add(FindingCode.WEEKEND_ROWS.with(Severity.INFO, "rows", rows, "reason", "CURRENCIES_NOT_NAMED"));
    } else if (pair == null || !pair.getIsCryptocurrency()) {
      findings.add(FindingCode.WEEKEND_ROWS.with("rows", rows, "option", EndpointOption.SKIP_WEEKEND_DATA));
    }
  }

  static boolean isAscending(EndpointProbe page) {
    List<Historyquote> rows = page.delivered();
    for (int i = 1; i < rows.size(); i++) {
      if (rows.get(i).getDate().isBefore(rows.get(i - 1).getDate())) {
        return false;
      }
    }
    return true;
  }

  private void addPageFindings(EndpointRun run, List<Finding> findings) {
    EndpointProbe first = run.pages().getFirst();
    LocalDate start = earliest(first);
    LocalDate end = latest(first);
    boolean startMissing = start.isAfter(first.from().plusDays(MAX_DAYS_WITHOUT_ROW));
    boolean endMissing = end.isBefore(today.minusDays(MAX_DAYS_WITHOUT_ROW));
    int rows = first.delivered().size();
    Integer pageSize = run.endpoint().getMaxDataPoints();
    if (pageSize == null) {
      if (USUAL_PAGE_SIZES.contains(rows) && (startMissing || endMissing)) {
        findings.add(FindingCode.PAGE_LIMIT_SUSPECTED.with("rows", rows, "firstDate", start, "lastDate", end));
      }
      return;
    }
    if (rows >= pageSize && startMissing && !endMissing) {
      findings.add(FindingCode.PAGES_FROM_END.with("requestedFrom", first.from(), "firstDate", start, "lastDate", end));
    }
    if (run.pages().size() > 1 && !run.pages().get(1).usable().isEmpty()) {
      LocalDate next = earliest(run.pages().get(1));
      if (!next.isAfter(first.lastUsableDate())) {
        findings
            .add(FindingCode.PAGE_NOT_ADVANCING.with("requestedFrom", run.pages().get(1).from(), "firstDate", next));
      }
    }
  }

  private void addUsableFindings(EndpointRun run, List<Historyquote> rows, LocalDate historyStart,
      List<Finding> findings) {
    List<Historyquote> wrong = rows.stream().filter(row -> !isPrice(row.getClose())).toList();
    if (!wrong.isEmpty()) {
      findings.add(FindingCode.NON_POSITIVE_PRICE.with("rows", wrong.size(), "firstDate", wrong.getFirst().getDate()));
    }
    TreeSet<LocalDate> dates = new TreeSet<>(rows.stream().map(Historyquote::getDate).toList());
    if (dates.last().isBefore(today.minusDays(MAX_DAYS_WITHOUT_ROW))) {
      findings.add(FindingCode.STALE.with("lastDate", dates.last()));
    }
    rows.forEach(Historyquote::resetNonPositiveOhlcvToNull);
    long incomplete = rows.stream()
        .filter(row -> row.getOpen() == null || row.getHigh() == null || row.getLow() == null).count();
    if (incomplete > MISSING_OHLC_SHARE * rows.size()) {
      findings.add(FindingCode.NO_OHLC.with("rows", incomplete, "percent", round(100.0 * incomplete / rows.size(), 1)));
    }
    int gaps = 0;
    long largest = 0;
    LocalDate largestFrom = null;
    for (LocalDate date : dates) {
      LocalDate next = dates.higher(date);
      long days = next == null ? 0 : ChronoUnit.DAYS.between(date, next);
      if (days > MAX_DAYS_WITHOUT_ROW) {
        gaps++;
        if (days > largest) {
          largest = days;
          largestFrom = date;
        }
      }
    }
    if (gaps > 0) {
      findings.add(FindingCode.GAPS.with("gaps", gaps, "largestDays", largest, "largestFrom", largestFrom));
    }
    LocalDate start = historyStart == null || dates.first().isBefore(historyStart) ? dates.first() : historyStart;
    if (cases.fromDate() == null && start.isAfter(today.minusYears(SHORT_HISTORY_YEARS))) {
      findings.add(FindingCode.SHORT_HISTORY.with("firstDate", start));
    }
  }

  private void evaluateIntraday(EndpointProbe probe, InstrumentType type, List<Finding> findings) {
    double last = probe.intraday().get("last");
    Double lastClose = lastCloses.get(type);
    if (!isPrice(last)) {
      findings.add(FindingCode.NON_POSITIVE_PRICE.with("last", String.valueOf(last)));
    } else if (lastClose != null && Math.abs(last / lastClose - 1) > INTRADAY_DEVIATION) {
      findings.add(FindingCode.INTRADAY_DEVIATES.with("last", last, "lastClose", lastClose, "percent",
          round(100 * (last / lastClose - 1), 1)));
    }
  }

  private static LocalDate earliest(EndpointProbe page) {
    return page.usable().stream().map(Historyquote::getDate).min(LocalDate::compareTo).orElse(null);
  }

  private static LocalDate latest(EndpointProbe page) {
    return page.usable().stream().map(Historyquote::getDate).max(LocalDate::compareTo).orElse(null);
  }

  private static boolean isPrice(double price) {
    return Double.isFinite(price) && price > 0;
  }

  // ------------------------------------------------ Comparison --------------------------------------------

  private Comparison compare(List<Historyquote> rows, Reference reference, boolean security, List<Finding> findings) {
    Map<LocalDate, Double> provider = new HashMap<>();
    rows.stream().filter(row -> isPrice(row.getClose()))
        .forEach(row -> provider.putIfAbsent(row.getDate(), row.getClose()));
    ConnectorQuoteComparison.Result result = ConnectorQuoteComparison.compare(provider, reference.closes());
    int days = result.days().size();
    if (result.tooShort()) {
      findings.add(FindingCode.COMPARISON_TOO_SHORT.with("commonDays", days, "needed",
          ConnectorQuoteComparison.MIN_COMMON_DAYS));
      return Comparison.ofStatus(ComparisonStatus.TOO_SHORT, days);
    }
    Double correlation = result.rankCorrelation() == null ? null : round(result.rankCorrelation(), 3);
    if (!result.sameInstrument()) {
      findings.add(FindingCode.SUSPECT_SERIES.with("rankCorrelation", correlation, "commonDays", days));
      return new Comparison(ComparisonStatus.SUSPECT, days, result.days().getFirst(), result.days().getLast(), null,
          correlation, null, null);
    }
    boolean different = addFactorFinding(result.factor(), security ? reference.minorUnitDivider() : 1, findings);
    List<AdjustmentChange> changes = result.changes().stream()
        .map(change -> new AdjustmentChange(change.date(), round(change.factor(), 4),
            security && isSplit(change, result.days(), reference.splits()) ? FindingCode.SPLIT_NOT_ADJUSTED
                : FindingCode.OTHER_ADJUSTMENT))
        .toList();
    addChangeFinding(FindingCode.SPLIT_NOT_ADJUSTED, changes, findings);
    addChangeFinding(FindingCode.OTHER_ADJUSTMENT, changes, findings);
    different |= !changes.isEmpty();
    if (!result.outliers().isEmpty()) {
      List<LocalDate> outliers = result.outliers();
      findings.add(FindingCode.OUTLIER_DAYS.with("days", outliers.size(), "dates",
          outliers.subList(Math.max(0, outliers.size() - SHOWN_DATES), outliers.size())));
    }
    if (!different) {
      findings.add(
          FindingCode.PRICES_MATCH.with("commonDays", days, "daysOffByMoreThanHalfPercent", result.daysOffHalfPct()));
    }
    return new Comparison(different ? ComparisonStatus.DIFFERENT : ComparisonStatus.MATCH, days,
        result.days().getFirst(), result.days().getLast(), round(result.factor(), 4), correlation,
        changes.subList(Math.max(0, changes.size() - SHOWN_CHANGES), changes.size()), changes.size());
  }

  private boolean addFactorFinding(double factor, double minorUnitDivider, List<Finding> findings) {
    if (minorUnitDivider != 1 && !def.isGbxDividerEnabled()
        && Math.abs(factor / minorUnitDivider - 1) <= FACTOR_TOLERANCE) {
      findings.add(FindingCode.MINOR_UNIT.with("factor", round(factor, 4), "field", "gbxDividerEnabled"));
      return true;
    }
    if (Math.abs(factor - 1) > ConnectorQuoteComparison.TOLERANCE) {
      findings.add(FindingCode.PRICE_FACTOR.with("factor", round(factor, 4)));
      return true;
    }
    return false;
  }

  private static void addChangeFinding(FindingCode code, List<AdjustmentChange> changes, List<Finding> findings) {
    List<LocalDate> dates = changes.stream().filter(change -> change.kind() == code).map(AdjustmentChange::date)
        .toList();
    if (!dates.isEmpty()) {
      findings.add(code.with("changes", dates.size(), "lastDate", dates.getLast()));
    }
  }

  /** A change on the day of a split, give or take a few trading days, with the ratio of the split. */
  private static boolean isSplit(ConnectorQuoteComparison.Change change, List<LocalDate> days, List<Split> splits) {
    return splits.stream().anyMatch(split -> {
      long daysBefore = days.stream().filter(day -> day.isBefore(split.date())).count();
      return Math.abs(change.index() - daysBefore) <= MAX_DAYS_FROM_SPLIT
          && Math.abs(change.factor() / split.factor() - 1) <= FACTOR_TOLERANCE;
    });
  }

  private static double round(double value, int digits) {
    double scale = Math.pow(10, digits);
    return Math.round(value * scale) / scale;
  }
}
