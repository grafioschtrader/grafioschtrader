package grafioschtrader.securityaction.research;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.dto.RecordedSplit;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.research.ResearchTestDoubles;
import grafioschtrader.research.SecurityIdentifiers;

/**
 * The statements of the notices are those of Nasdaq, the pages around them are not. The course of XXII is the published
 * one: eight reverse splits within three and a half years, each with a new CUSIP.
 */
class NasdaqNoticeChainTest {

  private static final LocalDate CREATED = LocalDate.of(2022, 3, 1);

  private static final List<NasdaqNotice> XXII = List.of(
      xxii("ECA2023-386", "one-for-fifteen (1-15)", "Wednesday, July 5, 2023", "90137F202"),
      xxii("ECA2024-154", "one-for-sixteen (1-16)", "Tuesday, April 2, 2024", "90137F301"),
      xxii("ECA2024-608", "one-for-one hundred and thirty five (1-135)", "Tuesday, December 17, 2024", "90137F400"),
      // The notice of June 20, 2025 on 90137F509 is missing, as in the results of a web search
      xxii("ECA2026-44", "one-for-fifteen (1-15)", "Monday, January 26, 2026", "90137F608"),
      xxii("ECA2026-396", "one-for-twenty (1-20)", "Friday, June 12, 2026", "90137F707"),
      xxii("ECA2026-786", "one-for-fifty eight (1-58)", "Thursday, November 5, 2026", "90137F806"),
      xxii("ECA2026-968", "one-for-ten (1-10)", "Wednesday, December 23, 2026", "90137F889"));

  private static final List<RecordedSplit> SPLITS = List.of(split("2023-07-05", 15), split("2024-04-02", 16),
      split("2024-12-17", 135), split("2025-06-20", 23), split("2026-01-26", 15), split("2026-06-12", 20),
      split("2026-11-05", 58), split("2026-12-23", 10));

  private static RecordedSplit split(String date, int oldUnits) {
    return new RecordedSplit(LocalDate.parse(date), oldUnits, 1);
  }

  private static NasdaqNotice xxii(String id, String ratio, String date, String cusip) {
    return notice(id, "22nd Century Group, Inc. (XXII) will effect a " + ratio + " reverse split of its common stock.",
        "The reverse stock split will become effective on " + date + ".", cusip).orElseThrow();
  }

  private static Optional<NasdaqNotice> notice(String id, String terms, String date, String cusip) {
    String page = "<html><head><title>Equity Corporate Actions Alert</title></head><body><table><tr><td>Press Release</td><td>"
        + terms + "  " + date + "  In conjunction with the reverse split, the CUSIP number will change to " + cusip
        + ". If you would like to register as a market maker, contact Nasdaq.</td></tr></table></body></html>";
    String url = NasdaqNotice.address(id);
    return ResearchTestDoubles.reader(Map.of(url, page)).read(id, url)
        .flatMap(document -> NasdaqNotice.parse(id, document));
  }

  private static Security security(String ticker, String cusip) {
    Security security = new Security();
    security.setTickerSymbol(ticker);
    security.setCurrency("USD");
    security.setIsin(isin(cusip));
    Stockexchange stockexchange = new Stockexchange();
    stockexchange.setCountryCode("US");
    security.setStockexchange(stockexchange);
    return security;
  }

  private static String isin(String cusip) {
    return SecurityIdentifiers.isinOfSameCountry(cusip, "US");
  }

  private static List<String> steps(NasdaqNoticeChain.Result result) {
    return result.steps().stream().map(NasdaqNoticeChainTest::describe).toList();
  }

  private static String describe(SecurityActionStep step) {
    return step.actionDate() + " " + SecurityIdentifiers.nationalOf(step.isinOld()) + " "
        + SecurityIdentifiers.nationalOf(step.isinNew()) + " " + step.fromFactor() + ":" + step.toFactor();
  }

  @Test
  @DisplayName("A recorded reverse split without a notice leaves a gap instead of a wrong successor")
  void gapOfMissingNotice() {
    NasdaqNoticeChain.Result result = NasdaqNoticeChain.follow(security("XXII", "90137F103"), CREATED, XXII, SPLITS);

    assertThat(steps(result)).containsExactly("2023-07-05 90137F103 90137F202 15:1",
        "2024-04-02 90137F202 90137F301 16:1", "2024-12-17 90137F301 90137F400 135:1",
        "2026-06-12 90137F608 90137F707 20:1", "2026-11-05 90137F707 90137F806 58:1",
        "2026-12-23 90137F806 90137F889 10:1");
    assertThat(result.presentIsin()).isEqualTo(isin("90137F889"));
    assertThat(result.steps().get(1).evidence()).extracting(evidence -> evidence.url())
        .containsExactly(NasdaqNotice.address("ECA2024-154"), NasdaqNotice.address("ECA2023-386"));
    assertThat(result.steps().get(1).evidence().getFirst().terms()).isEqualTo(
        "22nd Century Group, Inc. (XXII) will effect a one-for-sixteen (1-16) reverse split of its common stock.");
    assertThat(result.steps().get(1).evidence().getFirst().identifiers())
        .isEqualTo("In conjunction with the reverse split, the CUSIP number will change to 90137F301.");
  }

  @Test
  @DisplayName("Without recorded splits only numbers that follow each other are connected")
  void withoutRecordedSplits() {
    NasdaqNoticeChain.Result result = NasdaqNoticeChain.follow(security("XXII", "90137F608"), CREATED, XXII, List.of());

    // The last number, 88 after 80, needs the recorded split
    assertThat(steps(result)).containsExactly("2026-06-12 90137F608 90137F707 20:1",
        "2026-11-05 90137F707 90137F806 58:1");
    assertThat(result.presentIsin()).isEqualTo(isin("90137F889"));
    assertThat(steps(NasdaqNoticeChain.follow(security("XXII", "90137F400"), CREATED, XXII.subList(2, 4), List.of())))
        .isEmpty();
  }

  @Test
  @DisplayName("The present security and that of another issuer with the same ticker have no step")
  void nothingToFollow() {
    assertThat(NasdaqNoticeChain.follow(security("XXII", "90137F889"), CREATED, XXII, SPLITS))
        .isEqualTo(new NasdaqNoticeChain.Result(List.of(), null));
    assertThat(NasdaqNoticeChain.follow(security("XXII", "103197604"), CREATED, XXII, SPLITS))
        .isEqualTo(new NasdaqNoticeChain.Result(List.of(), null));
  }

  @Test
  @DisplayName("Ratios with decimals, an earlier change of the par value and a day without weekday are read")
  void variants() {
    assertThat(notice("ECA2026-981",
        "SMX (Security Matters) Public Limited Company (SMX) will effect a one-for-3.737366 reverse split and par value change of its Ordinary Shares.",
        "The reverse stock split and par value change from US$0.01 to US$0.04 will become effective on Monday, December 28, 2026.",
        "G8267K224")).hasValueSatisfying(notice -> {
          assertThat(notice.ticker()).isEqualTo("SMX");
          assertThat(notice.oldUnits()).isEqualTo(3_737_366);
          assertThat(notice.newUnits()).isEqualTo(1_000_000);
        });
    assertThat(notice("ECA2026-201",
        "Auddia Inc. (AUUD) will effect a one-for-seven point seven (1-7.7) reverse split of its common stock.",
        "The reverse stock split will become effective on April 1, 2026.", "05072K404")).hasValueSatisfying(notice -> {
          assertThat(notice.hasRatio(77, 10)).isTrue();
          assertThat(notice.date()).isEqualTo("2026-04-01");
        });
    assertThat(notice("ECA2026-549",
        "SU Group Holdings Limited (SUGP) will effect a one-for-five (1-5) reverse split of its Class A Ordinary Shares.",
        "The company previously changed its par value effective on July 2, 2026. Subsequently, the reverse stock split is expected to become effective on Thursday, August 6, 2026.",
        "G8552M141")).hasValueSatisfying(notice -> assertThat(notice.date()).isEqualTo("2026-08-06"));
    // The check digit is wrong
    assertThat(notice("ECA2026-1", "Auddia Inc. (AUUD) will effect a one-for-two (1-2) reverse split.",
        "The reverse stock split will become effective on April 1, 2026.", "05072K405")).isEmpty();
  }

  @Test
  @DisplayName("Only the notices about reverse splits are taken from the feed")
  void feed() {
    List<String> items = new ArrayList<>();
    items.add(item("ECA2026-995",
        "Information Regarding the Reverse Stock Split and CUSIP Number Change for A &amp; B (SEGG)"));
    items.add(item("ECA2026-996", "Information Regarding the Symbol Change of C (CCCC)"));
    assertThat(
        NasdaqNoticeFeedService.entries("<?xml version=\"1.0\"?><rss version=\"2.0\"><channel><title>Nasdaq</title>"
            + String.join("", items) + "</channel></rss>")).singleElement().satisfies(entry -> {
              assertThat(entry.id()).isEqualTo("ECA2026-995");
              assertThat(entry.tickers()).containsExactly("SEGG");
            });
  }

  private static String item(String id, String title) {
    return "<item><title>" + id + " - " + title + "</title><link>http://www.nasdaqtrader.com/TraderNews.aspx?id=" + id
        + "</link></item>";
  }
}
