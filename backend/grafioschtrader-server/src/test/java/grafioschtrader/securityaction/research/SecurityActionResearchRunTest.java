package grafioschtrader.securityaction.research;

import static grafioschtrader.securityaction.research.ResearchTestDoubles.PROSHARES_2024;
import static grafioschtrader.securityaction.research.ResearchTestDoubles.PROSHARES_2025;
import static grafioschtrader.securityaction.research.ResearchTestDoubles.PROSHARES_2026;
import static grafioschtrader.securityaction.research.ResearchTestDoubles.TRIVAGO;
import static grafioschtrader.securityaction.research.ResearchTestDoubles.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.function.Function;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;

import grafiosch.entities.User;
import grafiosch.exceptions.TaskBackgroundException;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.dto.SecurityActionStep.Allotment;
import grafioschtrader.entities.Security;
import grafioschtrader.securityaction.research.ResearchTestDoubles.FakeModels;
import grafioschtrader.securityaction.research.ResearchTestDoubles.FakeSearch;
import grafioschtrader.securityaction.research.ResearchTestDoubles.FreeSearchGate;
import grafioschtrader.securityaction.research.SecurityActionResearchRun.Case;
import grafioschtrader.securityaction.research.SecurityActionResearchRun.CaseCheck;
import grafioschtrader.securityaction.research.SecurityActionResearchRun.Finding;
import grafioschtrader.securityaction.research.SecurityActionResearchRun.Services;
import grafioschtrader.service.SecurityActionStepCheck;
import grafioschtrader.types.SecurityActionResearchOutcome;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.udffill.ai.AIChatModelProvider;
import grafioschtrader.udffill.http.FakeHttpTransport.Answer;
import grafioschtrader.udffill.http.UDFFillHttpException;

/** The course of a research with the published notices, a simulated search and a simulated model. */
class SecurityActionResearchRunTest {

  private static final Duration TIME = Duration.ofMinutes(20);
  private static final String NOTICE = "https://example.com/notice";
  private static final SecurityActionStepCheck CHECK = new SecurityActionStepCheck(null) {
    @Override
    public boolean isPrivateHere(String isin, String currency) {
      return false;
    }
  };

  private static Security security(String name, String ticker, String isin) {
    Security security = new Security();
    security.setName(name);
    security.setTickerSymbol(ticker);
    security.setIsin(isin);
    security.setCurrency("USD");
    return security;
  }

  private static final Security BITI = security("ProShares Short Bitcoin ETF", "BITI", "US74347G2912");

  private static Finding run(Security security, String target, FakeSearch search, FakeModels models,
      Map<String, String> pages, CaseCheck check, Duration time) throws TaskBackgroundException {
    return new SecurityActionResearchRun(new Services(search, new FreeSearchGate(), ResearchTestDoubles.reader(pages),
        models, new ResearchStepVerifier(CHECK)), new Case(1, security, target, List.of()), new User(1), check, time)
            .execute();
  }

  /** The steps found in a single page for one answer of the model. */
  private static List<SecurityActionStep> steps(Security security, String url, Function<String, String> answer,
      Map<String, String> pages) throws TaskBackgroundException {
    return run(security, null, new FakeSearch(Map.of(security.getIsin(), List.of(url))),
        new FakeModels(List.of(answer)), pages, () -> true, TIME).steps();
  }

  private static String result(String... steps) {
    return "{\"result\":{\"outcome\":\"ACTIONS\",\"steps\":[" + String.join(",", steps) + "],\"openPoints\":\"\"}}";
  }

  private static String isinChange(String date, String old, String target, int from, int to, String source, int ids,
      int dateLine, int terms) {
    return """
        {"event":"ISIN_CHANGE","date":"%s","isinOld":"%s","isinNew":"%s","oldUnits":%d,"newUnits":%d,\
        "sources":[{"source":"%s","ids":[%d,%d],"date":[%d,%d],"terms":[%d,%d]}]}""".formatted(date, old, target, from,
        to, source, ids, ids, dateLine, dateLine, terms, terms);
  }

  private static String describe(SecurityActionStep step) {
    return step.actionDate() + " " + step.isinOld() + " " + step.isinNew() + " " + step.fromFactor() + ":"
        + step.toFactor();
  }

  // ---- the published notices

  @Test
  @DisplayName("BITI needs a second search with the intermediate CUSIP and gives two steps")
  void chainOfTwoSteps() throws TaskBackgroundException {
    FakeSearch search = new FakeSearch(
        Map.of("US74350X2071", List.of(PROSHARES_2026), "74347G184 reverse split", List.of(PROSHARES_2024)));
    FakeModels models = new FakeModels(List.of(
        _ -> "```json\n{\"request\":{\"search\":{\"identifiers\":[\"74347G184\",\"US0378331005\"],\"event\":\"REVERSE_SPLIT\"}}}\n```",
        prompt -> result(
            isinChange("2026-11-19", "74347G184", "74350X207", 2, 1, "S1", line(prompt, "S1", "74350X207"),
                line(prompt, "S1", "November 19, 2026"), line(prompt, "S1", "74350X207")),
            isinChange("2024-11-07", "US74347G2912", "74347G184", 5, 1, "S2", line(prompt, "S2", "74347G291"),
                line(prompt, "S2", "November 7, 2024"), line(prompt, "S2", "74347G291")))));
    Finding finding = run(BITI, "US74350X2071", search, models, Map.of(), () -> true, TIME);

    assertThat(finding.steps()).extracting(SecurityActionResearchRunTest::describe)
        .containsExactly("2024-11-07 US74347G2912 US74347G1849 5:1", "2026-11-19 US74347G1849 US74350X2071 2:1");
    assertThat(finding.steps()).allSatisfy(step -> assertThat(step.currencyNew()).isEqualTo("USD"));
    assertThat(finding.steps().getFirst().evidence()).singleElement().satisfies(evidence -> {
      assertThat(evidence.url()).isEqualTo(PROSHARES_2024);
      assertThat(evidence.identifiers()).isEqualTo("BITI | ProShares Short Bitcoin ETF | 1:5 | 74347G291 | 74347G184");
      assertThat(evidence.date()).contains("November 7, 2024");
    });
    assertThat(search.queries).first().asString().contains("US74347G2912 74347G291 US74350X2071 74350X207 BITI");
    // The model may not send an identifier that no source has named to the search service
    assertThat(search.queries).hasSize(2).last().asString().doesNotContain("US0378331005");
    assertThat(finding.research().outcome()).isEqualTo(SecurityActionResearchOutcome.ACTIONS);
    assertThat(finding.research().urls()).containsExactly(PROSHARES_2026, PROSHARES_2024);
  }

  @Test
  @DisplayName("SETH and BITO follow from one line of their notice")
  void singleSteps() throws TaskBackgroundException {
    assertThat(steps(security("ProShares Short Ether ETF", "SETH", "US74349Y2090"), PROSHARES_2025,
        prompt -> result(isinChange("2025-11-20", "US74349Y2090", "US74350P5926", 4, 1, "S1",
            line(prompt, "S1", "74350P592"), line(prompt, "S1", "November 20, 2025"), line(prompt, "S1", "74350P592"))),
        Map.of())).extracting(SecurityActionResearchRunTest::describe)
            .containsExactly("2025-11-20 US74349Y2090 US74350P5926 4:1");
    assertThat(steps(security("ProShares Bitcoin ETF", "BITO", "US74347G4405"), PROSHARES_2026,
        // The check digit of the model is wrong, the one of the source counts
        prompt -> result(isinChange("2026-11-19", "US74347G4405", "US74350X4059", 2, 1, "S1",
            line(prompt, "S1", "74350X405"), line(prompt, "S1", "November 19, 2026"), line(prompt, "S1", "74350X405"))),
        Map.of())).extracting(SecurityActionResearchRunTest::describe)
            .containsExactly("2026-11-19 US74347G4405 US74350X4051 2:1");
  }

  @Test
  @DisplayName("The notice of Deutsche Bank on TRVG is read as a PDF; the traded receipts decide on the ratio")
  void depositaryReceiptFromPdf() throws TaskBackgroundException {
    List<SecurityActionStep> steps = steps(security("trivago N.V. ADR", "TRVG", "US89686D1054"), TRIVAGO, prompt -> {
      int ids = line(prompt, "S1", "89686D105) for one");
      return result("""
          {"event":"ISIN_CHANGE","date":"2023-11-17","isinOld":"US89686D1054","isinNew":"US89686D3035","oldUnits":5,\
          "newUnits":1,"sources":[{"source":"S1","ids":[%d,%d],"date":[%d,%d],"terms":[%d,%d]}]}""".formatted(ids,
          ids + 1, line(prompt, "S1", "Effective Date"), line(prompt, "S1", "Effective Date"),
          line(prompt, "S1", "one (1) for five (5)"), line(prompt, "S1", "one (1) for five (5)")));
    }, Map.of());
    assertThat(steps).extracting(SecurityActionResearchRunTest::describe)
        .containsExactly("2023-11-17 US89686D1054 US89686D3035 5:1");
    assertThat(steps.getFirst().evidence().getFirst().page()).isPositive();
  }

  // ---- references that prove nothing

  @Test
  @DisplayName("Lines that do not exist, lack a value or name a third security prove nothing")
  void refusedReferences() throws TaskBackgroundException {
    List<Function<String, String>> wrong = new ArrayList<>();
    wrong.add(_ -> result(isinChange("2026-11-19", "74347G184", "74350X207", 2, 1, "S1", 9999, 9999, 9999)));
    wrong.add(_ -> result(isinChange("2026-11-19", "74347G184", "74350X207", 2, 1, "S9", 1, 1, 1)));
    // The new identifier of BITO, once from the line of BITI and once from both lines
    wrong.add(prompt -> biti26(prompt, "74350X405", 2, "2026-11-19", 0));
    wrong.add(prompt -> biti26(prompt, "74350X405", 2, "2026-11-19", 1));
    wrong.add(prompt -> biti26(prompt, "74350X207", 2, "2026-11-19", 1));
    wrong.add(prompt -> biti26(prompt, "74350X207", 3, "2026-11-19", 0));
    wrong.add(prompt -> biti26(prompt, "74350X207", 2, "2026-11-20", 0));
    for (Function<String, String> answer : wrong) {
      assertThat(
          steps(security("ProShares Short Bitcoin ETF", "BITI", "US74347G1849"), PROSHARES_2026, answer, Map.of()))
              .isEmpty();
    }
    assertThat(steps(security("ProShares Short Bitcoin ETF", "BITI", "US74347G1849"), PROSHARES_2026,
        prompt -> biti26(prompt, "74350X207", 2, "2026-11-19", 0), Map.of())).hasSize(1);
  }

  @Test
  @DisplayName("A split of the reported security does not belong to the case, a proved step that leads to it does")
  void onlyConnectedSteps() throws TaskBackgroundException {
    FakeSearch search = new FakeSearch(Map.of("US74350X2071", List.of(PROSHARES_2026)));
    // The change to the new identifier is claimed without a proof, and once more as a split of the new security
    Finding split = run(security("ProShares Short Bitcoin ETF", "BITI", "US74347G1849"), "US74350X2071", search,
        new FakeModels(List.of(prompt -> {
          int ids = line(prompt, "S1", "74350X207");
          int date = line(prompt, "S1", "November 19, 2026");
          return result(isinChange("2026-11-19", "74347G184", "74350X207", 1, 1, "S1", ids, date, ids),
              isinChange("2026-11-19", "74350X207", "74350X207", 2, 1, "S1", ids, date, ids));
        })), Map.of(), () -> true, TIME);
    assertThat(split.steps()).isEmpty();
    assertThat(split.research().droppedSteps()).isEqualTo(2);
    assertThat(split.research().outcome()).isEqualTo(SecurityActionResearchOutcome.UNCLEAR);

    // The step from the first ISIN is unknown, the one to the reported ISIN is kept
    Finding gap = run(BITI, "US74350X2071", search,
        new FakeModels(List.of(prompt -> biti26(prompt, "74350X207", 2, "2026-11-19", 0))), Map.of(), () -> true, TIME);
    assertThat(gap.steps()).extracting(SecurityActionResearchRunTest::describe)
        .containsExactly("2026-11-19 US74347G1849 US74350X2071 2:1");
  }

  // ---- identifiers that stand apart

  private static final String DEPOSITARY = "https://example.com/depositary";
  private static final String EXCHANGE = "https://example.com/exchange";
  /** The lines of the depositary's page on TRVG that name identifiers, the date or the change. */
  private static final String DEPOSITARY_PAGE = """
      <p>CUSIP | 89686D105 (Inactive)</p><p>Exchange | NASDAQ</p><p>Country | Netherlands</p><p>Ratio</p>
      <p>Structure | Sponsored</p><p>DR ISIN | US89686D1054</p><p>%s</p><p>Sector | Media</p>
      <p>Inactive Date | 11/17/2023</p>
      <p>Product Milestones | CUSIP change (new: 89686D303) due to reverse stock split effective 11/17/2023.</p>""";
  private static final String UNDERLYING = "ORD ISIN | NL0012088579";
  private static final String EXCHANGE_PAGE = """
      <p>Trivago N.V. (TRVG) will effect a one-for-five (1-5) reverse split of its American Depositary Shares. The
      reverse stock split will become effective on Friday, November 17, 2023. The CUSIP number will change to
      89686D303.</p>""";

  private static Finding trivago(String target, String depositaryPage, String exchangePage)
      throws TaskBackgroundException {
    Security security = security("Trivago NV", "TRVG", "US89686D1054");
    FakeModels models = new FakeModels(List.of(prompt -> {
      int ids = line(prompt, "S1", "89686D303)");
      return result("""
          {"event":"ISIN_CHANGE","date":"2023-11-17","isinOld":"US89686D1054","isinNew":"US89686D3035","oldUnits":5,\
          "newUnits":1,"sources":[{"source":"S1","ids":[%d,%d],"date":[%d,%d]},\
          {"source":"S2","ids":[1,1],"date":[1,1],"terms":[1,1]}]}""".formatted(ids, ids, ids, ids));
    }));
    return run(security, target, new FakeSearch(Map.of("US89686D1054", List.of(DEPOSITARY, EXCHANGE))), models,
        Map.of(DEPOSITARY, depositaryPage, EXCHANGE, exchangePage), () -> true, TIME);
  }

  @Test
  @DisplayName("TRVG: the depositary's page names both identifiers apart, the exchange states the ratio")
  void identifiersApartAndRatioOfSecondSource() throws TaskBackgroundException {
    SecurityActionStep step = trivago("US89686D3035", DEPOSITARY_PAGE.formatted(UNDERLYING), EXCHANGE_PAGE).steps()
        .getFirst();
    assertThat(describe(step)).isEqualTo("2023-11-17 US89686D1054 US89686D3035 5:1");
    assertThat(step.evidence()).hasSize(2);
    assertThat(step.evidence().getFirst().identifiers()).contains("89686D105", "89686D303")
        .doesNotContain("NL0012088579");
    assertThat(step.evidence().getFirst().terms()).isNull();
    assertThat(step.evidence().getLast().url()).isEqualTo(EXCHANGE);
    assertThat(step.evidence().getLast().terms()).contains("one-for-five");
  }

  @Test
  @DisplayName("Identifiers apart prove nothing next to another security or without the reported ISIN")
  void identifiersApartRefused() throws TaskBackgroundException {
    String page = DEPOSITARY_PAGE.formatted(UNDERLYING);
    assertThat(trivago("US89686D3035", DEPOSITARY_PAGE.formatted("Other fund | 74347G184"), EXCHANGE_PAGE).steps())
        .isEmpty();
    assertThat(trivago(null, page, EXCHANGE_PAGE).steps()).isEmpty();
    assertThat(trivago("US74350X2071", page, EXCHANGE_PAGE).steps()).isEmpty();
    // The second source has to name the security, its date and the ratio
    assertThat(trivago("US89686D3035", page, EXCHANGE_PAGE.replace("89686D303", "74347G184")).steps()).isEmpty();
    assertThat(trivago("US89686D3035", page, EXCHANGE_PAGE.replace("November 17", "November 20")).steps()).isEmpty();
    assertThat(trivago("US89686D3035", page, EXCHANGE_PAGE.replace("one-for-five (1-5)", "announced")).steps())
        .isEmpty();
  }

  private static String biti26(String prompt, String target, int from, String date, int additionalLines) {
    int ids = line(prompt, "S1", "74347G184");
    int effective = line(prompt, "S1", "November 19, 2026");
    return result("""
        {"event":"ISIN_CHANGE","date":"%s","isinOld":"74347G184","isinNew":"%s","oldUnits":%d,"newUnits":1,\
        "sources":[{"source":"S1","ids":[%d,%d],"date":[%d,%d],"terms":[%d,%d]}]}""".formatted(date, target, from, ids,
        ids + additionalLines, effective, effective, ids, ids));
  }

  // ---- mergers and spin-offs

  private static final Security OLD = security("Old Company", "OLDC", "US0378331005");

  private static SecurityActionStep single(String page, String step) throws TaskBackgroundException {
    List<SecurityActionStep> steps = steps(OLD, NOTICE, _ -> result(step), Map.of(NOTICE, page));
    assertThat(steps).hasSize(1);
    return steps.getFirst();
  }

  private static final String REFERENCE = "\"sources\":[{\"source\":\"S1\",\"ids\":[1,1],\"date\":[2,2],\"terms\":[3,3]}]";

  @Test
  @DisplayName("Mergers fill the fields of their kind and no others")
  void mergers() throws TaskBackgroundException {
    String page = "<p>Old Company (OLDC) merges into New Company, ISIN US5949181045.</p><p>Effective 2 March 2026.</p>";
    SecurityActionStep cash = single(page + "<p>Holders receive $54.20 in cash per share.</p>", """
        {"event":"MERGER","date":"2026-03-02","isinOld":"US0378331005","cashAmount":54.2,"cashCurrency":"USD",%s}"""
        .formatted(REFERENCE));
    assertThat(cash.cashAmount()).isEqualTo(54.2);
    assertThat(cash.isinNew()).isNull();
    assertThat(cash.fromFactor()).isNull();
    SecurityActionStep mixed = single(page + "<p>Each share becomes 0.4937 shares and USD 12.50 in cash.</p>", """
        {"event":"MERGER","date":"2026-03-02","isinOld":"US0378331005","isinNew":"US5949181045","currencyNew":"USD",\
        "oldUnits":1,"newUnits":0.4937,"cashAmount":12.5,"cashCurrency":"USD",%s}""".formatted(REFERENCE));
    assertThat(List.of(mixed.fromFactor(), mixed.toFactor())).containsExactly(10000, 4937);
    assertThat(mixed.isinNew()).isEqualTo("US5949181045");
    assertThat(mixed.cashAmount()).isEqualTo(12.5);
    SecurityActionStep shares = single(page + "<p>Three new shares for every 2 old shares.</p>", """
        {"event":"MERGER","date":"2026-03-02","isinOld":"US0378331005","isinNew":"US5949181045","currencyNew":"USD",\
        "oldUnits":2,"newUnits":3,%s}""".formatted(REFERENCE));
    assertThat(shares.cashAmount()).isNull();
    // No line names the trading currency of the successor
    assertThat(shares.currencyNew()).isNull();
    // GT keeps the cash in the currency of the old instrument; another one leaves the terms open
    SecurityActionStep foreign = single(page + "<p>Each share becomes 1 share... and CHF 12.50 for 2.</p>", """
        {"event":"MERGER","date":"2026-03-02","isinOld":"US0378331005","isinNew":"US5949181045","oldUnits":1,\
        "newUnits":2,"cashAmount":12.5,"cashCurrency":"CHF",%s}""".formatted(REFERENCE));
    assertThat(foreign.cashAmount()).isNull();
    assertThat(foreign.fromFactor()).isNull();
  }

  @Test
  @DisplayName("A spin-off with two targets gives one allotment each; a target the source does not name refuses the step")
  void spinOff() throws TaskBackgroundException {
    String page = """
        <p>Old Company (OLDC) separates two businesses.</p><p>Effective date: 03/02/2026</p>
        <p>One share of A (ISIN US5949181045) for every four shares and 1 share of B (US0231351067) for every ten,
        both trading in USD.</p>""";
    String step = """
        {"event":"SPIN_OFF","date":"2026-03-02","isinOld":"US0378331005","targets":[{"isin":"US5949181045",\
        "currency":"USD","oldUnits":4,"newUnits":1},{"isin":"%s","currency":"USD","oldUnits":10,"newUnits":1}],%s}""";
    SecurityActionStep spinOff = single(page, step.formatted("US0231351067", REFERENCE));
    assertThat(spinOff.event()).isEqualTo(SecurityActionStepEvent.SPIN_OFF);
    assertThat(spinOff.allotments()).containsExactlyInAnyOrder(new Allotment("US5949181045", "USD", 4, 1, null),
        new Allotment("US0231351067", "USD", 10, 1, null));
    assertThat(spinOff.isinNew()).isNull();
    assertThat(spinOff.fromFactor()).isNull();
    assertThat(steps(OLD, NOTICE, _ -> result(step.formatted("US88160R1014", REFERENCE)), Map.of(NOTICE, page)))
        .isEmpty();
  }

  @Test
  @DisplayName("A ratio of 1 to 1 needs a statement that the units stay the same; a kept ISIN makes a split")
  void unchangedUnitsAndSplit() throws TaskBackgroundException {
    String change = """
        {"event":"ISIN_CHANGE","date":"2026-03-02","isinOld":"US0378331005","isinNew":"US5949181045","oldUnits":1,\
        "newUnits":1,%s}""".formatted(REFERENCE);
    String page = "<p>US0378331005 becomes US5949181045</p><p>2026-03-02</p><p>%s</p>";
    assertThat(single(page.formatted("The number of shares remains unchanged."), change).toFactor()).isEqualTo(1);
    assertThat(steps(OLD, NOTICE, _ -> result(change), Map.of(NOTICE, page.formatted("See item 1 on page 1."))))
        .isEmpty();
    SecurityActionStep split = single("<p>OLDC</p><p>March 2nd, 2026</p><p>four-for-one split</p>", """
        {"event":"ISIN_CHANGE","date":"2026-03-02","isinOld":"US0378331005","isinNew":"US0378331005","oldUnits":1,\
        "newUnits":4,%s}""".formatted(REFERENCE));
    assertThat(split.event()).isEqualTo(SecurityActionStepEvent.SPLIT);
    assertThat(split.isinNew()).isNull();
  }

  // ---- limits and failures

  @Test
  @DisplayName("A model that only asks ends after three rounds, three searches and six sources")
  void limits() {
    List<String> urls = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      urls.add("https://example.com/" + i);
    }
    FakeSearch search = new FakeSearch(Map.of("US0378331005", urls));
    FakeModels asking = new FakeModels(
        List.of(_ -> "{\"request\":{\"search\":{\"identifiers\":[\"US0378331005\"],\"event\":\"MERGER\"}}}"));
    assertFails("gt.security.action.research.provider", search, asking, () -> true, TIME);
    assertThat(asking.prompts).hasSize(3);
    assertThat(asking.prompts.getLast()).contains("This is the last round");
    assertThat(search.queries).hasSize(3);
    assertThat(asking.prompts.getLast().split("\\[cannot be read]", -1)).hasSizeLessThanOrEqualTo(7);
  }

  @Test
  @DisplayName("A truncated answer, a changed case and too little time end the run; the last two without a paid call")
  void earlyEnds() {
    FakeSearch search = new FakeSearch(Map.of());
    String complete = result(isinChange("2026-11-19", "74347G184", "74350X207", 2, 1, "S1", 1, 1, 1));
    assertFails("gt.security.action.research.provider", search,
        new FakeModels(List.of(_ -> complete.substring(0, complete.length() - 30))), () -> true, TIME);
    FakeModels models = new FakeModels(List.of(_ -> complete));
    assertFails("gt.security.action.research.changed", search, models, () -> false, TIME);
    assertFails("gt.security.action.research.time", search, models, () -> true, Duration.ofSeconds(59));
    assertThat(models.prompts).isEmpty();
  }

  private static void assertFails(String messageKey, FakeSearch search, FakeModels models, CaseCheck check,
      Duration time) {
    assertThatThrownBy(() -> run(OLD, null, search, models, Map.of(), check, time)).isInstanceOfSatisfying(
        TaskBackgroundException.class, e -> assertThat(e.getErrorMessagesKey()).isEqualTo(messageKey));
  }

  @Test
  @DisplayName("An answer with three steps and two sources each stays below the output limit")
  void answerFitsTheOutputLimit() {
    String step = isinChange("2026-11-19", "US74347G1849", "US74350X2071", 2, 1, "S1", 141, 145, 141).replace("}]}",
        "},{\"source\":\"S2\",\"ids\":[141,142],\"date\":[145,146],\"terms\":[141,142]}]}");
    String answer = result(step, step, step).replace("\"openPoints\":\"\"",
        "\"openPoints\":\"" + "word ".repeat(60) + "\"");
    assertThat(new JTokkitTokenCountEstimator().estimate(answer)).isLessThan(AIChatModelProvider.MAX_OUTPUT_TOKENS);
  }

  @Test
  @DisplayName("A redirect of a document to a private address is refused")
  void privateRedirect() {
    assertThatThrownBy(() -> ResearchTestDoubles.http(
        uri -> uri.getHost().equals("10.0.0.5") ? Answer.status(200) : Answer.redirect("https://10.0.0.5/notice.pdf"))
        .fetchDocument("https://example.com/a.pdf")).isInstanceOf(UDFFillHttpException.class);
  }

  // ---- notations

  @ParameterizedTest
  @CsvSource(delimiter = '|', textBlock = """
      effective November 7, 2024            | true
      effective Nov. 7th, 2024              | true
      mit Wirkung vom 7. November 2024      | true
      le 7 novembre 2024                    | true
      07.11.2024                            | true
      2024-11-07T00:00                      | false
      2024-11-07                            | true
      11/07/2024                            | true
      November 17, 2024                     | false
      November 2024                         | false
      """)
  void dates(String text, boolean found) {
    assertThat(QuotationMatcher.date(text, LocalDate.of(2024, 11, 7)).isPresent()).isEqualTo(found);
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', textBlock = """
      1:5                      | 5      | true
      one-for-five             | 5      | true
      for every twenty-five    | 25     | true
      every twenty-five shares | 5      | false
      1,234.50 CHF             | 1234.5 | true
      1'234.50                 | 1234.5 | true
      0,4937 Aktien            | 0.4937 | true
      USD12.50                 | 12.5   | true
      $12.50                   | 12.5   | true
      12.50                    | 5      | false
      74347G291                | 291    | false
      """)
  void numbers(String text, double value, boolean found) {
    OptionalInt position = QuotationMatcher.number(text, value);
    assertThat(position.isPresent()).isEqualTo(found);
  }

  @Test
  @DisplayName("A long quotation is cut around the value it proves")
  void quotationIsCut() {
    String text = "x ".repeat(600) + "2024-11-07" + " y".repeat(600);
    String cut = QuotationMatcher.cut(text, text.indexOf("2024"));
    assertThat(cut).hasSize(QuotationMatcher.MAX_QUOTATION).contains("2024-11-07");
  }
}
