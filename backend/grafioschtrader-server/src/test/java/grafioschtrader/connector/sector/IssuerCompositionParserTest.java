package grafioschtrader.connector.sector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.connector.sector.IssuerCompositionConnector.Rejection;
import grafioschtrader.entities.Security;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.sector.SectorCalculator;
import grafioschtrader.sector.SectorMappings;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.WeightUnit;

/**
 * Parsers of issuer holdings and fund allocations against selected source fields and synthetic answers, offline.
 */
class IssuerCompositionParserTest {
  private static final long UNZIPPED = 1_000_000;
  private static final int ROWS = 100;

  @Test
  @DisplayName("iShares zips the parallel columns by row and reads the yyyyMMdd effective date")
  void isharesHoldings() throws Rejection {
    CompositionAnswer answer = IsharesCompositionConnector.parseHoldings(ishares("251882", """
        "holdingPercent": {"value": [6.5, 3.5, 0.25]},
        "isin": {"value": ["US0378331005", "-", "-"]},
        "exchange": {"value": ["NASDAQ", "New York Stock Exchange Inc.", "-"]},
        "ticker": {"value": ["AAPL", "BRKB", "USD"]},
        "assetClass": {"value": ["Equity", "Equity", "Cash"]},
        "sectorName": {"value": ["Information Technology", "Financials", "Cash and/or Derivatives"]},
        "countryOfRisk": {"value": ["United States", "United States", "-"]}"""), "251882",
        SectorMatchMethod.PRODUCT_LINK);

    assertThat(answer.outcome()).isEqualTo(SectorOutcome.VALID);
    assertThat(answer.unit()).isEqualTo(WeightUnit.PERCENT);
    assertThat(answer.asOfDate()).isEqualTo(LocalDate.of(2026, 11, 28));
    assertThat(((HoldingsContent) answer.content()).positions()).containsExactly(
        new RawPosition("US0378331005", "NASDAQ", "AAPL", null, "United States", "Equity", "Information Technology",
            6.5, null),
        new RawPosition(null, "New York Stock Exchange Inc.", "BRKB", null, "United States", "Equity", "Financials",
            3.5, null),
        new RawPosition(null, null, "USD", null, null, "Cash", "Cash and/or Derivatives", 0.25, null));
  }

  @Test
  @DisplayName("iShares parses numeric productId and asOfDate as returned by the institutional Swiss feed")
  void isharesNumericMetadata() throws Rejection {
    // Three rows of the 2026-12-10 institutional en_CH holdings for 253717 (IE00B53L4X51).
    String holdings = """
        {"productId": 253717, "componentsByNameMap": {"holdings": {"containersByNameMap": {"all": {
          "dataPointsByNameMap": {
            "asOfDate": {"value": 20261210},
            "holdingPercent": {"value": [15.59724, 0.19006, 0.0]},
            "isin": {"value": ["IT0005239360", null, "IT0025496206"]},
            "exchange": {"value": ["Borsa Italiana", null, "Italian Derivatives Market"]},
            "ticker": {"value": ["UCG", "EUR", "STZ6"]},
            "assetClass": {"value": ["Equity", "Cash", "Futures"]},
            "sectorName": {"value": ["Financials", "Cash and/or Derivatives", "Cash and/or Derivatives"]},
            "countryOfRisk": {"value": ["Italy", "European Union", null]}}}}}}}""";
    var answer = IsharesCompositionConnector.parseHoldings(holdings, "253717", SectorMatchMethod.PRODUCT_LINK);
    assertThat(answer.outcome()).isEqualTo(SectorOutcome.VALID);
    assertThat(answer.asOfDate()).isEqualTo(LocalDate.of(2026, 12, 10));
    assertThat(((HoldingsContent) answer.content()).positions()).containsExactly(
        new RawPosition("IT0005239360", "Borsa Italiana", "UCG", null, "Italy", "Equity", "Financials", 15.59724, null),
        new RawPosition(null, null, "EUR", null, "European Union", "Cash", "Cash and/or Derivatives", 0.19006, null),
        new RawPosition("IT0025496206", "Italian Derivatives Market", "STZ6", null, null, "Futures",
            "Cash and/or Derivatives", 0.0, null));
    String facts = """
        {"productId": 253717, "componentsByNameMap": {"keyFundFacts": {"containersByNameMap": {"default": {
          "dataPointsByNameMap": {"productStructure": {"value": "Physical"}}}}}}}""";
    assertThat(IsharesCompositionConnector.parseStructure(facts, "253717")).isEqualTo(Replication.PHYSICAL);
  }

  @Test
  @DisplayName("iShares preserves bond sector keys and percentages when the exchange is absent")
  void isharesDebt() throws Rejection {
    // Four rows of the 2026-12-10 en_CH holdings for 291773, retaining the original weights and identifiers.
    String file = ishares("291773", """
        "holdingPercent": {"value": [1.05267, 0.02289, 0.01248, 0.0063]},
        "isin": {"value": ["CND10008WR28", "CA13509PKM46", "US95000U4M21", "US02079KCS42"]},
        "exchange": {"value": [null, null, null, null]},
        "ticker": {"value": ["CGB", "CANHOU", "WFC", "GOOGL"]},
        "assetClass": {"value": ["Fixed Income", "Fixed Income", "Fixed Income", "Fixed Income"]},
        "sectorName": {"value": ["Treasuries", "Government Guaranteed", "Banking", "Technology"]}""")
        .replace("20261128", "20261210");
    var answer = IsharesCompositionConnector.parseHoldings(file, "291773", SectorMatchMethod.ISSUER_REF);
    assertThat(((HoldingsContent) answer.content()).positions()).containsExactly(
        new RawPosition("CND10008WR28", null, "CGB", null, null, "Fixed Income", "Treasuries", 1.05267, null),
        new RawPosition("CA13509PKM46", null, "CANHOU", null, null, "Fixed Income", "Government Guaranteed", 0.02289,
            null),
        new RawPosition("US95000U4M21", null, "WFC", null, null, "Fixed Income", "Banking", 0.01248, null),
        new RawPosition("US02079KCS42", null, "GOOGL", null, null, "Fixed Income", "Technology", 0.0063, null));
  }

  @Test
  @DisplayName("iShares parses Treasury bond funds when ticker and exchange columns are absent")
  void isharesDebtWithoutTickerOrExchange() throws Rejection {
    // Shape of product 239454 (iShares 20+ Year Treasury Bond ETF): ticker is absent and exchange holds nulls.
    String withoutTicker = ishares("239454", """
        "holdingPercent": {"value": [50.0, 49.95, 0.05]},
        "isin": {"value": ["US912810UU06", "US912810UW61", null]},
        "exchange": {"value": [null, null, null]},
        "assetClass": {"value": ["Fixed Income", "Fixed Income", "Cash"]},
        "sectorName": {"value": ["Treasuries", "Treasuries", "Cash and/or Derivatives"]},
        "countryOfRisk": {"value": ["United States", "United States", "United States"]},
        "issueName": {"value": ["TREASURY BOND (2OLD)", "TREASURY BOND (OLD)", "USD CASH"]},
        "marketCurrencyCode": {"value": ["USD", "USD", "USD"]}""");
    var answer = IsharesCompositionConnector.parseHoldings(withoutTicker, "239454", SectorMatchMethod.PRODUCT_LINK);
    assertThat(answer.outcome()).isEqualTo(SectorOutcome.VALID);
    assertThat(((HoldingsContent) answer.content()).positions()).containsExactly(
        new RawPosition("US912810UU06", null, null, "TREASURY BOND (2OLD)", "United States", "Fixed Income",
            "Treasuries", 50.0, "USD"),
        new RawPosition("US912810UW61", null, null, "TREASURY BOND (OLD)", "United States", "Fixed Income",
            "Treasuries", 49.95, "USD"),
        new RawPosition(null, null, null, "USD CASH", "United States", "Cash", "Cash and/or Derivatives", 0.05, "USD"));

    // Omitting exchange as well is accepted for funds identified by ISIN.
    String withoutTickerAndExchange = ishares("239456", """
        "holdingPercent": {"value": [99.93, 0.07]},
        "isin": {"value": ["US91282CQQ77", null]},
        "assetClass": {"value": ["Fixed Income", "Money Market"]},
        "sectorName": {"value": ["Treasuries", "Cash and/or Derivatives"]}""");
    var noExchange = IsharesCompositionConnector.parseHoldings(withoutTickerAndExchange, "239456",
        SectorMatchMethod.PRODUCT_LINK);
    assertThat(((HoldingsContent) noExchange.content()).positions()).containsExactly(
        new RawPosition("US91282CQQ77", null, null, null, null, "Fixed Income", "Treasuries", 99.93, null),
        new RawPosition(null, null, null, null, null, "Money Market", "Cash and/or Derivatives", 0.07, null));
  }

  @Test
  @DisplayName("iShares parses optional marketCurrencyCode on local-currency and hard-currency bond funds")
  void isharesMarketCurrencyCode() throws Rejection {
    // Product 251724 shape (EM Local Govt Bond): varying local denomination currencies.
    String localFund = ishares("251724",
        """
            "holdingPercent": {"value": [40.0, 35.0, 25.0]},
            "isin": {"value": ["BRSTNCLTN7W3", "MX0MGO0000P2", "IDG000018706"]},
            "exchange": {"value": [null, null, null]},
            "ticker": {"value": ["BLTN", "MBONO", "INDOGB"]},
            "assetClass": {"value": ["Fixed Income", "Fixed Income", "Fixed Income"]},
            "sectorName": {"value": ["Sovereign", "Sovereign", "Sovereign"]},
            "countryOfRisk": {"value": ["Brazil", "Mexico", "Indonesia"]},
            "issueName": {"value": ["BRAZIL FEDERATIVE REPUBLIC OF", "MEXICO (UNITED MEXICAN STATES)", "INDONESIA (REPUBLIC OF)"]},
            "marketCurrencyCode": {"value": ["brl", "MXN", "IDR"]}""");
    var localAnswer = IsharesCompositionConnector.parseHoldings(localFund, "251724", SectorMatchMethod.PRODUCT_LINK);
    assertThat(((HoldingsContent) localAnswer.content()).positions()).containsExactly(
        new RawPosition("BRSTNCLTN7W3", null, "BLTN", "BRAZIL FEDERATIVE REPUBLIC OF", "Brazil", "Fixed Income",
            "Sovereign", 40.0, "BRL"),
        new RawPosition("MX0MGO0000P2", null, "MBONO", "MEXICO (UNITED MEXICAN STATES)", "Mexico", "Fixed Income",
            "Sovereign", 35.0, "MXN"),
        new RawPosition("IDG000018706", null, "INDOGB", "INDONESIA (REPUBLIC OF)", "Indonesia", "Fixed Income",
            "Sovereign", 25.0, "IDR"));

    // Product 251847 shape ($ EM Corp Bond): predominantly USD denomination with placeholder on cash.
    String hardFund = ishares("251847", """
        "holdingPercent": {"value": [55.0, 44.0, 1.0]},
        "isin": {"value": ["US71647NAF69", "US87927VAM00", null]},
        "exchange": {"value": [null, null, null]},
        "ticker": {"value": ["PETBRA", "TITIM", "USD"]},
        "assetClass": {"value": ["Fixed Income", "Fixed Income", "Cash"]},
        "sectorName": {"value": ["Energy", "Communications", "Cash and/or Derivatives"]},
        "countryOfRisk": {"value": ["Brazil", "Turkey", "-"]},
        "issueName": {"value": ["PETROBRAS GLOBAL FINANCE BV", "TURK TELEKOMUNIKASYON AS", "USD CASH"]},
        "marketCurrencyCode": {"value": ["USD", "USD", "-"]}""");
    var hardAnswer = IsharesCompositionConnector.parseHoldings(hardFund, "251847", SectorMatchMethod.PRODUCT_LINK);
    assertThat(((HoldingsContent) hardAnswer.content()).positions()).extracting(RawPosition::currency)
        .containsExactly("USD", "USD", null);

    // Absent optional marketCurrencyCode column yields null currencies without rejecting the payload.
    String withoutCurrency = ishares("251847", """
        "holdingPercent": {"value": [100.0]},
        "exchange": {"value": [null]},
        "ticker": {"value": ["PETBRA"]},
        "assetClass": {"value": ["Fixed Income"]},
        "sectorName": {"value": ["Energy"]}""");
    var omitted = IsharesCompositionConnector.parseHoldings(withoutCurrency, "251847", SectorMatchMethod.PRODUCT_LINK);
    assertThat(((HoldingsContent) omitted.content()).positions()).extracting(RawPosition::currency)
        .containsExactly((String) null);

    // Present marketCurrencyCode column with unequal length is rejected.
    String shortCurrency = ishares("251847", """
        "holdingPercent": {"value": [60.0, 40.0]},
        "exchange": {"value": [null, null]},
        "ticker": {"value": ["PETBRA", "TITIM"]},
        "assetClass": {"value": ["Fixed Income", "Fixed Income"]},
        "sectorName": {"value": ["Energy", "Communications"]},
        "marketCurrencyCode": {"value": ["USD"]}""");
    assertThatThrownBy(
        () -> IsharesCompositionConnector.parseHoldings(shortCurrency, "251847", SectorMatchMethod.PRODUCT_LINK))
            .isInstanceOfSatisfying(Rejection.class,
                e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.STRUCTURE_CHANGED));
  }

  @Test
  @DisplayName("Yahoo retains a pure bond split with or without a sector array and never applies equity sectors")
  void yahooDebt() {
    String json = """
        {"quoteSummary":{"result":[{"topHoldings":{"stockPosition":{"raw":0},"bondPosition":{"raw":0.9},
        "convertiblePosition":{"raw":0.1}%s}}]}}""";
    for (String suffix : List.of("", ",\"sectorWeightings\":[{\"technology\":{\"raw\":1}}]")) {
      var answer = YahooCompositionConnector.parse(json.formatted(suffix));
      assertThat(answer.outcome()).isEqualTo(SectorOutcome.VALID);
      var mappings = new SectorMappings(Map.of(), Map.of(), Map.of(), false);
      var result = SectorCalculator.calculate(answer, mappings, null, AssetclassType.FIXED_INCOME);
      assertThat(result.unmapped()).isEmpty();
      var weights = result.distribution().weights();
      assertThat(weights).hasSize(2);
      assertThat(weights.get(new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.UNCLASSIFIED)).weight())
          .isEqualTo(0.9);
      assertThat(weights.get(new WeightKey(SectorSleeve.CONVERTIBLE_BOND, EconomicSector.UNCLASSIFIED)).weight())
          .isEqualTo(0.1);
    }
    assertThat(YahooCompositionConnector.parse(json.formatted("").replace("\"raw\":0}", "\"raw\":0.2}")).outcome())
        .isEqualTo(SectorOutcome.STRUCTURE_CHANGED);
  }

  @Test
  @DisplayName("iShares rejects unequal columns and an answer for another product")
  void isharesRejections() {
    String unequal = ishares("251882", """
        "holdingPercent": {"value": [6.5, 3.5]},
        "exchange": {"value": ["NASDAQ"]},
        "ticker": {"value": ["AAPL", "MSFT"]},
        "assetClass": {"value": ["Equity", "Equity"]},
        "sectorName": {"value": ["Information Technology", "Information Technology"]}""");
    assertThatThrownBy(() -> IsharesCompositionConnector.parseHoldings(unequal, "251882", SectorMatchMethod.ISSUER_REF))
        .isInstanceOfSatisfying(Rejection.class,
            e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.STRUCTURE_CHANGED));
    assertThatThrownBy(() -> IsharesCompositionConnector.parseHoldings(unequal, "999999", SectorMatchMethod.ISSUER_REF))
        .isInstanceOfSatisfying(Rejection.class, e -> assertThat(e.getMessage()).contains("Product id"));
    String shortCountries = ishares("251882", """
        "holdingPercent": {"value": [6.5, 3.5]},
        "exchange": {"value": ["NASDAQ", "NASDAQ"]},
        "ticker": {"value": ["AAPL", "MSFT"]},
        "assetClass": {"value": ["Equity", "Equity"]},
        "sectorName": {"value": ["Information Technology", "Information Technology"]},
        "countryOfRisk": {"value": ["United States"]}""");
    assertThatThrownBy(
        () -> IsharesCompositionConnector.parseHoldings(shortCountries, "251882", SectorMatchMethod.ISSUER_REF))
            .isInstanceOfSatisfying(Rejection.class,
                e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.STRUCTURE_CHANGED));
    String shortTicker = ishares("251882", """
        "holdingPercent": {"value": [6.5, 3.5]},
        "ticker": {"value": ["AAPL"]},
        "assetClass": {"value": ["Equity", "Equity"]},
        "sectorName": {"value": ["Information Technology", "Information Technology"]}""");
    assertThatThrownBy(
        () -> IsharesCompositionConnector.parseHoldings(shortTicker, "251882", SectorMatchMethod.ISSUER_REF))
            .isInstanceOfSatisfying(Rejection.class, e -> {
              assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.STRUCTURE_CHANGED);
              assertThat(e.getMessage()).isEqualTo("Unequal column ticker");
            });
    String missingSector = ishares("251882", """
        "holdingPercent": {"value": [6.5, 3.5]},
        "assetClass": {"value": ["Equity", "Equity"]}""");
    assertThatThrownBy(
        () -> IsharesCompositionConnector.parseHoldings(missingSector, "251882", SectorMatchMethod.ISSUER_REF))
            .isInstanceOfSatisfying(Rejection.class, e -> {
              assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.STRUCTURE_CHANGED);
              assertThat(e.getMessage()).isEqualTo("Missing column sectorName");
            });
  }

  @Test
  @DisplayName("iShares product structure Physical and Synthetic are connector evidence, anything else is unknown")
  void isharesStructure() throws Rejection {
    assertThat(IsharesCompositionConnector.parseStructure(structure("Physical"), "251882"))
        .isEqualTo(Replication.PHYSICAL);
    assertThat(IsharesCompositionConnector.parseStructure(structure("Synthetic"), "251882"))
        .isEqualTo(Replication.SYNTHETIC);
    assertThat(IsharesCompositionConnector.parseStructure(structure("Optimised"), "251882"))
        .isEqualTo(Replication.UNKNOWN);
  }

  @Test
  @DisplayName("Xtrackers locates the header by name, resolves shared strings and sparse cells, reads fractions")
  void xtrackersHoldings() throws Exception {
    Sheet sheet = new Sheet();
    sheet.row(1, "As of", 46351);
    sheet.row(3, "Name", "ISIN", "Country", "Exchange", "Type of Security", "Industry Classification", "Weighting");
    sheet.row(4, "SAP SE", "DE0007164600", "Germany", "XETRA", "Equities", "Software", 0.6);
    // Sparse row: neither name nor country nor industry is written.
    sheet.row(5, null, "-", null, "-", "Cash", null, 0.4);
    sheet.row(7, "Source: synthetic test file");

    CompositionAnswer answer = XtrackersCompositionConnector.parse(sheet.xlsx(), UNZIPPED, ROWS,
        SectorMatchMethod.ISSUER_REF);

    assertThat(answer.unit()).isEqualTo(WeightUnit.FRACTION);
    assertThat(answer.asOfDate()).isEqualTo(LocalDate.of(2026, 11, 25));
    assertThat(((HoldingsContent) answer.content()).positions()).containsExactly(
        new RawPosition("DE0007164600", "XETRA", null, "SAP SE", null, "Equities", "Software", 0.6, null),
        new RawPosition(null, null, null, null, null, "Cash", null, 0.4, null));
  }

  @Test
  @DisplayName("Xtrackers yields INSUFFICIENT for a weight published as N/A")
  void xtrackersMissingWeight() throws IOException {
    Sheet sheet = new Sheet();
    sheet.row(1, "ISIN", "Exchange", "Type of Security", "Weighting");
    sheet.row(2, "DE0007164600", "XETRA", "Equities", "N/A");
    byte[] xlsx = sheet.xlsx();

    assertThatThrownBy(() -> XtrackersCompositionConnector.parse(xlsx, UNZIPPED, ROWS, SectorMatchMethod.ISSUER_REF))
        .isInstanceOfSatisfying(Rejection.class,
            e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.INSUFFICIENT));
  }

  @Test
  @DisplayName("Xtrackers leaves out futures and warrants without a weight but not an equity without one")
  void xtrackersWeightlessDerivatives() throws Exception {
    Sheet sheet = new Sheet();
    sheet.row(1, "Name", "ISIN", "Exchange", "Type of Security", "Weighting");
    sheet.row(2, "TOYOTA MOTOR CORP", "JP3633400001", "Tokyo Stock Exchange", "Equities", 1.0);
    sheet.row(3, "TOPIX INDX FUTR   MAR27", "___ADI391CG7", "-", "Future", "N/A");
    sheet.row(4, "CONSTELLATION SOFTWARE INC", "CA21037X1345", "-", "Warrants", "N/A");

    CompositionAnswer answer = XtrackersCompositionConnector.parse(sheet.xlsx(), UNZIPPED, ROWS,
        SectorMatchMethod.ISSUER_REF);

    assertThat(((HoldingsContent) answer.content()).positions()).containsExactly(new RawPosition("JP3633400001",
        "Tokyo Stock Exchange", null, "TOYOTA MOTOR CORP", null, "Equities", null, 1.0, null));

    sheet.row(5, "HITACHI LTD", "JP3788600009", "Tokyo Stock Exchange", "Equities", "N/A");
    byte[] xlsx = sheet.xlsx();
    assertThatThrownBy(() -> XtrackersCompositionConnector.parse(xlsx, UNZIPPED, ROWS, SectorMatchMethod.ISSUER_REF))
        .isInstanceOfSatisfying(Rejection.class,
            e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.INSUFFICIENT));
  }

  @Test
  @DisplayName("SPDR reads the As of metadata, keeps a CUSIP out of the ISIN and recognises the cash row")
  void spdrHoldings() throws Exception {
    Sheet sheet = new Sheet();
    sheet.row(1, "Fund Name:", "SPDR S&P 500 ETF Trust");
    sheet.row(2, "Ticker Symbol:", "SPY");
    sheet.row(3, "Holdings:", "As of 25-Nov-2026");
    sheet.row(5, "Name", "Ticker", "Identifier", "SEDOL", "Weight", "Sector", "Shares Held", "Local Currency");
    sheet.row(6, "APPLE INC", "AAPL", "037833100", "2046251", 60.5, "Information Technology", 1000, "USD");
    sheet.row(7, "SAP SE ADR", "SAP", "US8030542042", "-", 29.5, "Information Technology", 10, "USD");
    sheet.row(8, "US DOLLAR", "CASH_USD", "-", "-", 10.0, "-", 5, "USD");
    sheet.row(10, "Past performance is no guarantee of future results.");

    CompositionAnswer answer = SpdrCompositionConnector.parse(sheet.xlsx(), UNZIPPED, ROWS, true,
        SectorMatchMethod.PRODUCT_LINK);

    assertThat(answer.unit()).isEqualTo(WeightUnit.PERCENT);
    assertThat(answer.asOfDate()).isEqualTo(LocalDate.of(2026, 11, 25));
    assertThat(((HoldingsContent) answer.content()).positions()).containsExactly(
        new RawPosition(null, null, "AAPL", "APPLE INC", null, "Equity", "Information Technology", 60.5, null),
        new RawPosition("US8030542042", null, "SAP", "SAP SE ADR", null, "Equity", "Information Technology", 29.5,
            null),
        new RawPosition(null, null, "CASH_USD", "US DOLLAR", null, "Cash", null, 10.0, null));
  }

  @Test
  @DisplayName("SPDR Europe reads Holdings As Of, skips currency and futures rows without weight, drops Unassigned")
  void spdrEuropeanHoldings() throws Exception {
    // Rows of the 2026-12-14 file of ZPRR GY (IE00BJ38QD84), shortened.
    Sheet sheet = new Sheet();
    sheet.row(1, "Fund Name:", "State Street SPDR Russell 2000 U.S. Small Cap UCITS ETF (Acc)");
    sheet.row(2, "ISIN:", "IE00BJ38QD84");
    sheet.row(3, "Ticker Symbol:", "ZPRR GY");
    sheet.row(4, "Holdings As Of:", "14-Dec-2026");
    sheet.row(5, "ISIN", "SEDOL", "Security Name", "Currency", "Number of Shares", "Percent of Fund",
        "Trade Country Name", "Local Price", "Sector Classification", "Industry Classification", "Base Market Value");
    sheet.row(6, "US74758T3032", "B7XJTN8", "Qualys Inc.", "USD", 56491.0, 60.0, "United States", 232.44, "Technology",
        "Software", 1.3130768E7);
    sheet.row(7, "US14174T1079", "BMP8TL6", "CareTrust REIT Inc.", "USD", 379072.0, "39.999999", "United States", 39.41,
        "Real Estate", "Health Care Reits", 1.4939228E7);
    sheet.row(8, "Unassigned", "Unassigned", "CONTRA SCPHARMACEUTICA", "USD", 97.0, "1.0E-6", "United States", 0.32,
        "Unassigned", "Unassigned", 31.04);
    sheet.row(9, "Unassigned", "Unassigned", "1RTY MAR27", "USD", 115.0, "-", "None", 132150.0, "Unassigned",
        "Unassigned", 1.519725E7);
    sheet.row(10, "Unassigned", "Unassigned", "U.S. Dollar", "USD", 1.1788536E7, "-", "United States", 1.0,
        "Unassigned", "Unassigned", 1.1788536E7);
    sheet.row(11, "Marketing communication");

    CompositionAnswer answer = SpdrCompositionConnector.parseEuropean(sheet.xlsx(), UNZIPPED, ROWS, true,
        SectorMatchMethod.PRODUCT_LINK);

    assertThat(answer.outcome()).isEqualTo(SectorOutcome.VALID);
    assertThat(answer.asOfDate()).isEqualTo(LocalDate.of(2026, 12, 14));
    assertThat(((HoldingsContent) answer.content()).positions())
        .containsExactly(
            new RawPosition("US74758T3032", null, null, "Qualys Inc.", null, "Equity", "Technology", 60.0, null),
            new RawPosition("US14174T1079", null, null, "CareTrust REIT Inc.", null, "Equity", "Real Estate", 39.999999,
                null),
            new RawPosition(null, null, null, "CONTRA SCPHARMACEUTICA", null, "Equity", null, 0.000001, null));

    // A bond fund has no sector column and names its cash rows Cash_<currency>.
    Sheet bonds = new Sheet();
    bonds.row(1, "Holdings As Of:", "14-Dec-2026");
    bonds.row(2, "ISIN", "SEDOL", "Security Name", "Currency Local", "PAR Value Local", "Percent of Fund");
    bonds.row(3, "FR001400H7V7", "BQ1RTT0", "France (Republic Of)", "EUR", 1.0E7, 99.9);
    bonds.row(4, "-", "-", "Cash_EUR", "EUR", 472771.33, 0.1);
    assertThat(((HoldingsContent) SpdrCompositionConnector
        .parseEuropean(bonds.xlsx(), UNZIPPED, ROWS, false, SectorMatchMethod.PRODUCT_LINK).content()).positions())
            .containsExactly(
                new RawPosition("FR001400H7V7", null, null, "France (Republic Of)", null, "Other", null, 99.9, null),
                new RawPosition(null, null, null, "Cash_EUR", null, "Cash", null, 0.1, null));
  }

  @Test
  @DisplayName("The decompressed size and the row count of a workbook are limited while reading")
  void workbookLimits() throws IOException {
    Sheet sheet = new Sheet();
    sheet.row(1, "ISIN", "Exchange", "Type of Security", "Weighting");
    for (int r = 2; r <= 20; r++) {
      sheet.row(r, "DE0007164600", "XETRA", "Equities", 0.05);
    }
    byte[] xlsx = sheet.xlsx();

    assertThatThrownBy(() -> XtrackersCompositionConnector.parse(xlsx, 200, ROWS, SectorMatchMethod.ISSUER_REF))
        .isInstanceOfSatisfying(Rejection.class,
            e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.INSUFFICIENT));
    assertThatThrownBy(() -> XtrackersCompositionConnector.parse(xlsx, UNZIPPED, 10, SectorMatchMethod.ISSUER_REF))
        .isInstanceOfSatisfying(Rejection.class, e -> assertThat(e.getMessage()).contains("rows"));
  }

  @Test
  @DisplayName("Only an HTTPS product link on an issuer host yields an identifier, by the fixed pattern of the host")
  void productLinks() {
    var ishares = new IsharesCompositionConnector(null, 1);
    var xtrackers = new XtrackersCompositionConnector(null, 1, 1, 1);
    var spdr = new SpdrCompositionConnector(null, 1, 1, 1);

    assertThat(identifier(ishares, "https://www.ishares.com/ch/privatanleger/de/produkte/251882/ishares-sp-500"))
        .isEqualTo("251882");
    assertThat(identifier(ishares, "https://www.ishares.com/it/investitore-privato/it/prodotti/253717/ishares-ftse"))
        .isEqualTo("253717");
    assertThat(identifier(ishares, "https://www.ishares.com/ch/professionnels/fr/produits/253717/ishares-ftse"))
        .isEqualTo("253717");
    assertThat(identifier(ishares, "https://www.ishares.com/de/privatanleger/de/produkte/253717")).isEqualTo("253717");
    assertThat(identifier(ishares, "https://www.blackrock.com/ch/individual/en/products/253717/ishares-ftse"))
        .isEqualTo("253717");
    assertThat(identifier(ishares, "https://www.ishares.com/de/privatanleger/de/produkte/253717x")).isNull();
    assertThat(identifier(ishares, "http://www.ishares.com/ch/products/251882/x")).isNull();
    assertThat(identifier(ishares, "https://www.ishares.com.example.org/ch/products/251882/x")).isNull();
    assertThat(identifier(ishares, "https://www.blackrock.com.example.org/ch/products/253717/x")).isNull();
    assertThat(identifier(xtrackers, "https://etf.dws.com/en-ch/LU0274211480-dax-ucits-etf-1c/"))
        .isEqualTo("LU0274211480");
    assertThat(identifier(xtrackers, "https://etf.dws.com/en-ch/LU0274211481-dax-ucits-etf-1c/")).isNull();
    assertThat(identifier(spdr, "https://www.ssga.com/us/en/intermediary/etfs/spdr-sp-500-etf-trust-spy"))
        .isEqualTo("SPY");
    assertThat(identifier(spdr, "https://www.ssga.com/us/en/intermediary/fixed-income")).isNull();
    assertThat(identifier(spdr, "https://www.ssga.com/ch/de_ch/intermediary/etfs/"
        + "state-street-spdr-russell-2000-us-small-cap-ucits-etf-acc-zprr-gy")).isEqualTo("ZPRR-GY");
    assertThat(
        identifier(spdr, "https://www.ssga.com/ch/de_ch/institutional/etfs/funds/spdr-msci-em-asia-ucits-etf-spya-gy"))
            .isEqualTo("SPYA-GY");
    assertThat(identifier(spdr, "https://www.ssga.com/ch/de_ch/intermediary/etfs/spdr-msci-europe-ucits-etf-str-fp"))
        .isEqualTo("STR-FP");
    assertThat(spdr.validReference("zprr gy")).isEqualTo("ZPRR-GY");
    assertThat(spdr.validReference("SPY")).isEqualTo("SPY");
  }

  @Test
  @DisplayName("Invesco details repeat the ISIN and give the replication; holdings without ISIN and with cash are cash")
  void invescoHoldings() throws Rejection {
    assertThat(InvescoCompositionConnector.parseDetails("""
        {"isin": "IE000OEF25S1", "replicationMethod": "Physical"}""", "IE000OEF25S1")).isEqualTo(Replication.PHYSICAL);
    assertThat(InvescoCompositionConnector.parseDetails("""
        {"isin": "IE00B3YCGJ38", "replicationMethod": "Synthetic"}""", "IE00B3YCGJ38"))
        .isEqualTo(Replication.SYNTHETIC);
    assertThatThrownBy(() -> InvescoCompositionConnector.parseDetails("""
        {"isin": "IE00B3YCGJ38", "replicationMethod": "Physical"}""", "IE000OEF25S1")).isInstanceOfSatisfying(
        Rejection.class, e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.NOT_FOUND));

    CompositionAnswer answer = InvescoCompositionConnector.parseHoldings("""
        {"effectiveDate": "2026-12-10", "numberOfHoldings": 3, "holdings": [
          {"name": "Cash and/or Derivatives", "weight": 0.14, "currency": "USD"},
          {"name": "ROBLOX CORP -CLASS A USD 0.0001", "isin": "US7710491033", "weight": 0.12, "currency": "USD"},
          {"name": "Unidentified", "weight": 0.01}]}""", true, Replication.PHYSICAL, SectorMatchMethod.ISIN);

    assertThat(answer.outcome()).isEqualTo(SectorOutcome.VALID);
    assertThat(answer.unit()).isEqualTo(WeightUnit.PERCENT);
    assertThat(answer.asOfDate()).isEqualTo(LocalDate.of(2026, 12, 10));
    assertThat(answer.replication()).isEqualTo(Replication.PHYSICAL);
    assertThat(((HoldingsContent) answer.content()).positions()).containsExactly(
        new RawPosition(null, null, null, "Cash and/or Derivatives", null, "Cash", null, 0.14, null),
        new RawPosition("US7710491033", null, null, "ROBLOX CORP -CLASS A USD 0.0001", null, "Equity", null, 0.12,
            null),
        new RawPosition(null, null, null, "Unidentified", null, "Other", null, 0.01, null));
  }

  @Test
  @DisplayName("VanEck accepts a fund only with the requested ticker and the domicile of the security's ISIN")
  void vanEckDetails() throws Rejection {
    assertThat(VanEckCompositionConnector
        .parseDetails(vanEckDetails("TRET", "The Netherlands", "Physical (Full Replication)"), "TRET", "NL0009690239"))
            .isEqualTo(Replication.PHYSICAL);
    assertThat(VanEckCompositionConnector
        .parseDetails(vanEckDetails("UCTSMH", "Ireland", "Physical (Full Replication)"), "UCTSMH", "IE00BMC38736"))
            .isEqualTo(Replication.PHYSICAL);
    assertThatThrownBy(() -> VanEckCompositionConnector
        .parseDetails(vanEckDetails("SMH", "USA", "Physical (Full Replication)"), "SMH", "IE00BMC38736"))
            .isInstanceOfSatisfying(Rejection.class,
                e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.NOT_FOUND));
    assertThatThrownBy(
        () -> VanEckCompositionConnector.parseDetails(vanEckDetails("SMHV", " -- ", " -- "), "SMHV", "IE00BMC38736"))
            .isInstanceOfSatisfying(Rejection.class,
                e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.NOT_FOUND));
    assertThat(VanEckCompositionConnector
        .candidates(new IssuerCompositionConnector.Reference("SMH", SectorMatchMethod.PRODUCT_LINK), "IE00BMC38736"))
            .containsExactly("SMH", "UCTSMH");
    assertThat(VanEckCompositionConnector
        .candidates(new IssuerCompositionConnector.Reference("SMH", SectorMatchMethod.ISSUER_REF), "IE00BMC38736"))
            .containsExactly("SMH");
  }

  @Test
  @DisplayName("VanEck reads percent strings with thousands separators and rejects rows of another fund")
  void vanEckHoldings() throws Rejection {
    CompositionAnswer answer = VanEckCompositionConnector.parseHoldings("""
        {"AsOfDate": "2026-12-11T00:00:00", "Holdings": [
          {"Ticker": "TRET", "Label": "WELL US", "Weight": "13.19", "HoldingName": "Welltower Inc",
           "AssetClass": "Stock", "Country": "United States", "Sector": "Real Estate", "ISIN": "US95040Q1040"},
          {"Ticker": "TRET", "Label": " -- ", "Weight": "0.23", "HoldingName": "Other/Cash",
           "AssetClass": "Cash", "Country": "", "Sector": "", "ISIN": ""}]}""", "TRET", Replication.PHYSICAL,
        SectorMatchMethod.PRODUCT_LINK);

    assertThat(answer.asOfDate()).isEqualTo(LocalDate.of(2026, 12, 11));
    assertThat(((HoldingsContent) answer.content()).positions()).containsExactly(new RawPosition("US95040Q1040", null,
        "WELL", "Welltower Inc", "United States", "Stock", "Real Estate", 13.19, null),
        new RawPosition(null, null, null, "Other/Cash", null, "Cash", null, 0.23, null));
    assertThatThrownBy(() -> VanEckCompositionConnector.parseHoldings("""
        {"AsOfDate": "2026-12-11T00:00:00", "Holdings": [
          {"Ticker": "SMH", "Weight": "12.35", "AssetClass": "Stock", "ISIN": "US11135F1012"}]}""", "UCTSMH",
        Replication.UNKNOWN, SectorMatchMethod.ISSUER_REF)).isInstanceOfSatisfying(Rejection.class,
            e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.STRUCTURE_CHANGED));
  }

  @Test
  @DisplayName("Invesco takes a UCITS ISIN from a product link, VanEck the ticker of the short or long page path")
  void invescoAndVanEckProductLinks() {
    var invesco = new InvescoCompositionConnector(null, 1);
    var vanEck = new VanEckCompositionConnector(null, 1);

    assertThat(identifier(invesco, "https://etf.invesco.com/ch/private/de/product/x/IE000OEF25S1"))
        .isEqualTo("IE000OEF25S1");
    assertThat(identifier(invesco, "https://www.invesco.com/us/etfs/US46090E1038")).isNull();
    assertThat(invesco.validReference("US46090E1038")).isNull();
    assertThat(identifier(vanEck, "https://www.vaneck.com/ch/de/tret/")).isEqualTo("TRET");
    assertThat(identifier(vanEck, "https://www.vaneck.com/ch/de/investments/exchange-traded-funds/equity/"
        + "tret-vaneck-global-real-estate-ucits-etf/")).isEqualTo("TRET");
    assertThat(identifier(vanEck, "https://www.vaneck.com/ch/de/investments/")).isNull();
    assertThat(VanEckCompositionConnector.domicileCountry("The Netherlands")).isEqualTo("NL");
    assertThat(VanEckCompositionConnector.domicileCountry("Ireland")).isEqualTo("IE");
    assertThat(VanEckCompositionConnector.domicileCountry("USA")).isEqualTo("US");
  }

  @Test
  @DisplayName("Amundi reads fractions, types and sectors of the requested product and its replication methodology")
  void amundiHoldings() throws Rejection {
    CompositionAnswer answer = AmundiCompositionConnector.parse("""
        {"products": [{"productId": "LU0252633754",
          "characteristics": {"ISIN": "LU0252633754", "FUND_REPLICATION_METHODOLOGY": "Direct(Physical)"},
          "composition": {"totalNumberOfInstruments": 2, "compositionData": [
            {"compositionCharacteristics": {"date": "2026-12-09", "name": "SIEMENS AG-REG", "weight": 0.11,
              "type": "EQUITY_ORDINARY", "sector": "Industrials", "isin": "DE0007236101",
              "countryOfRisk": "Germany"}, "weight": 0.11},
            {"compositionCharacteristics": {"date": "2026-12-09", "name": "EUR CASH", "weight": 0.001,
              "type": "CASH", "sector": ""}, "weight": 0.001}]}}]}""", "LU0252633754", SectorMatchMethod.ISIN);

    assertThat(answer.outcome()).isEqualTo(SectorOutcome.VALID);
    assertThat(answer.unit()).isEqualTo(WeightUnit.FRACTION);
    assertThat(answer.asOfDate()).isEqualTo(LocalDate.of(2026, 12, 9));
    assertThat(answer.replication()).isEqualTo(Replication.PHYSICAL);
    assertThat(((HoldingsContent) answer.content()).positions()).containsExactly(new RawPosition("DE0007236101", null,
        null, "SIEMENS AG-REG", "Germany", "EQUITY_ORDINARY", "Industrials", 0.11, null),
        new RawPosition(null, null, null, "EUR CASH", null, "CASH", null, 0.001, null));
    assertThatThrownBy(() -> AmundiCompositionConnector.parse("""
        {"products": []}""", "LU0252633754", SectorMatchMethod.ISIN)).isInstanceOfSatisfying(Rejection.class,
        e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.NOT_FOUND));
  }

  @Test
  @DisplayName("Amundi maps direct to physical and indirect or swap-based to synthetic replication")
  void amundiReplication() {
    assertThat(AmundiCompositionConnector.replication("Direct(Physical)")).isEqualTo(Replication.PHYSICAL);
    assertThat(AmundiCompositionConnector.replication("Indirect(Swap Based)")).isEqualTo(Replication.SYNTHETIC);
    assertThat(AmundiCompositionConnector.replication("Indirect (Unfunded swap)")).isEqualTo(Replication.SYNTHETIC);
    assertThat(AmundiCompositionConnector.replication(null)).isEqualTo(Replication.UNKNOWN);
  }

  @Test
  @DisplayName("Amundi takes the ISIN from a product link path and accepts old Lyxor links over HTTP as issuer proof")
  void amundiProductLinks() {
    var amundi = new AmundiCompositionConnector(null, 1);

    assertThat(identifier(amundi, "https://www.amundietf.ch/de/professionell/products/equity/"
        + "amundi-australia-spasx-200-ucits-etf-dist/lu0496786905")).isEqualTo("LU0496786905");
    assertThat(identifier(amundi,
        "https://www.lyxoretf.de/de/retail/products/equity-etf/" + "lyxor-cac-40-dr-ucits-etf-dist/fr0007052782/eur"))
            .isEqualTo("FR0007052782");
    assertThat(AmundiCompositionConnector
        .issuerLink("http://www.lyxoretf.ch/switzerland/de/instit/etffinder/lyxor-dax-dr-ucits-etf-capi/eur")).isTrue();
    assertThat(AmundiCompositionConnector.issuerLink("https://www.amundietf.ch.example.org/x")).isFalse();
    assertThat(amundi.validReference("US46090E1038")).isNull();
  }

  private static final String LANDG_CSV = """
      sep=,
      Basket NameL&G Clean Energy UCITS ETF
      ETF Trading IDIE00BK5BCH80
      Basket Trade Date2026-12-11
      Security Description,ISIN,Trading Currency,Constituent Weight (Base)
      AMERESCO INC USD 0.0001,US02361E1082,USD,0.017086924114
      "AMERICAN SUPERCONDUCTOR CO, USD 0.01",US0301112076,USD,0.015424115562
      CADELER PLC USD 1.0,GB00BN49H029,NOK,0.016933699637

      Cash Component is a balancing number.  Formula = "1 minus the sum of constituent weights"

      "Basket Client DisclaimerThe weightings and holdings ..."
      Record Count3
      """;

  @Test
  @DisplayName("L&G keeps quoted names and fractional weights at the trade date without adding the balancing cash")
  void landgHoldings() throws Rejection {
    CompositionAnswer answer = LandgCompositionConnector.parse(
        LANDG_CSV.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8), 3, true, Replication.PHYSICAL,
        SectorMatchMethod.ISIN);

    assertThat(answer.unit()).isEqualTo(WeightUnit.FRACTION);
    assertThat(answer.asOfDate()).isEqualTo(LocalDate.of(2026, 12, 11));
    assertThat(answer.replication()).isEqualTo(Replication.PHYSICAL);
    assertThat(((HoldingsContent) answer.content()).positions()).containsExactly(
        new RawPosition("US02361E1082", null, null, "AMERESCO INC USD 0.0001", null, "Equity", null, 0.017086924114,
            null),
        new RawPosition("US0301112076", null, null, "AMERICAN SUPERCONDUCTOR CO, USD 0.01", null, "Equity", null,
            0.015424115562, null),
        new RawPosition("GB00BN49H029", null, null, "CADELER PLC USD 1.0", null, "Equity", null, 0.016933699637, null));
  }

  @Test
  @DisplayName("L&G rejects a changed header or count and distinguishes missing weights and excessive row counts")
  void landgRejections() {
    rejectLandg(LANDG_CSV.replace("Record Count3", "Record Count4"), ROWS, SectorOutcome.STRUCTURE_CHANGED);
    rejectLandg(LANDG_CSV.replace("Trading Currency", "Currency"), ROWS, SectorOutcome.STRUCTURE_CHANGED);
    rejectLandg(LANDG_CSV.replace("0.015424115562", ""), ROWS, SectorOutcome.INSUFFICIENT);
    rejectLandg(LANDG_CSV, 2, SectorOutcome.INSUFFICIENT);
  }

  private static void rejectLandg(String csv, int limit, SectorOutcome outcome) {
    assertThatThrownBy(() -> LandgCompositionConnector.parse(csv.getBytes(StandardCharsets.UTF_8), limit, true,
        Replication.UNKNOWN, SectorMatchMethod.ISIN)).isInstanceOfSatisfying(Rejection.class,
            e -> assertThat(e.answer().outcome()).isEqualTo(outcome));
  }

  @Test
  @DisplayName("L&G matches the class by named catalogue columns and reads its document separately from fund facts")
  void landgProduct() throws Rejection {
    var funds = LandgCompositionConnector.fundList("""
        {"metadata":{"fund_fields":[{"code_name":"assetClass"},{"code_name":"fundPageURL"}],
          "share_class_fields":[{"code_name":"shareclassISIN"}]},
         "funds":[{"data":["Equity","/en/ch/adviser-wealth/fund-centre/ETF/Clean-Energy/"],
          "share_classes":[{"id":5185,"data":["IE00BK5BCH80"]}]}]}
        """);
    var share = funds.get("IE00BK5BCH80");
    assertThat(share.equity()).isTrue();
    String html = """
        <script type="application/json" id="static-data">
        {"pageSections":[
          {"canvas":{"part":{"downloads":{"part":{"data":{
            "5185":[{"url":"factsheet.pdf"},
              {"url":"https://fundcentres.lgim.com/srp/documents-id/\
        c896e05d-b8f2-4b8b-87cb-b8b8e5e8c488/Fundholdings.csv"}],
            "5186":[{"url":"report.pdf"}]}}}}}},
          {"canvas":{"part":{"fundFacts":{"part":{"replicationMethod":{"part":{
            "data":[["Replication method","Physical - full replication"]]}}}}}}}
        ]}
        </script>
        """;
    var product = LandgCompositionConnector.product(html, share.id());
    assertThat(product.documentId()).isEqualTo("c896e05d-b8f2-4b8b-87cb-b8b8e5e8c488");
    assertThat(product.replication()).isEqualTo(Replication.PHYSICAL);
    assertThat(LandgCompositionConnector
        .product(html.replace("Physical - full replication", "Synthetic - unfunded swap backed by collateral"),
            share.id())
        .replication()).isEqualTo(Replication.SYNTHETIC);
    assertThat(
        LandgCompositionConnector.product(html.replace("replicationMethod", "otherFact"), share.id()).replication())
            .isEqualTo(Replication.UNKNOWN);
    assertThatThrownBy(() -> LandgCompositionConnector.product(html, "5186")).isInstanceOfSatisfying(Rejection.class,
        e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.NOT_FOUND));
    assertThatThrownBy(() -> LandgCompositionConnector.product("Loading funds", share.id())).isInstanceOfSatisfying(
        Rejection.class, e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.STRUCTURE_CHANGED));
  }

  @Test
  @DisplayName("Only L&G hosts prove the issuer for a non-US share class when the link has no identifier")
  void landgProductLinks() {
    var connector = new LandgCompositionConnector(null, 1);
    Security fund = new Security();
    fund.setIsin("IE00BK5BCH80");
    for (String host : List.of("fundcentres.landg.com", "fundcentres.lgim.com", "am.landg.com", "www.lgim.com")) {
      fund.setProductLink("https://" + host + "/en/ch/adviser-wealth/fund-centre/ETF/Clean-Energy/");
      assertThat(connector.reference(fund, null))
          .isEqualTo(new IssuerCompositionConnector.Reference("IE00BK5BCH80", SectorMatchMethod.ISIN));
    }
    fund.setProductLink("https://fundcentres.landg.com.example.org/IE00BK5BCH80/");
    assertThat(connector.supports(fund, null)).isFalse();
    fund.setProductLink("https://fundcentres.landg.com/fund/");
    fund.setIsin("US46090E1038");
    assertThat(connector.supports(fund, null)).isFalse();
  }

  @Test
  @DisplayName("Countries resolve by the JDK's codes and English names only; other spellings await a mapping")
  void countrySpellings() {
    assertThat(EquityIdentifiers.countryCode("Switzerland")).isEqualTo("CH");
    assertThat(EquityIdentifiers.countryCode("united states")).isEqualTo("US");
    assertThat(EquityIdentifiers.countryCode("Türkiye")).isEqualTo("TR");
    assertThat(EquityIdentifiers.countryCode("ch")).isEqualTo("CH");
    assertThat(EquityIdentifiers.countryCode("USA")).isEqualTo("US");
    assertThat(EquityIdentifiers.countryCode("Turkey")).isNull();
    assertThat(EquityIdentifiers.countryCode("UK")).isNull();
    assertThat(EquityIdentifiers.countryCode("Hong Kong")).isNull();
    assertThat(EquityIdentifiers.countryCode("-")).isNull();
  }

  @Test
  @DisplayName("XLSX dates are read as English text and as Excel serial numbers of the 1900 date system")
  void workbookDates() {
    assertThat(XlsxSheetReader.date("As of 25-Nov-2026")).isEqualTo(LocalDate.of(2026, 11, 25));
    assertThat(XlsxSheetReader.date("Nov 25, 2026")).isEqualTo(LocalDate.of(2026, 11, 25));
    assertThat(XlsxSheetReader.date("45658")).isEqualTo(LocalDate.of(2025, 1, 1));
    assertThat(XlsxSheetReader.date("Holdings")).isNull();
  }

  private static String identifier(IssuerCompositionConnector connector, String link) {
    String path = IssuerCompositionConnector.linkPath(link, connector.hosts());
    return path == null ? null : connector.identifierInPath(path);
  }

  private static String ishares(String productId, String dataPoints) {
    return """
        {"productId": "%s", "componentsByNameMap": {"holdings": {"containersByNameMap": {"all": {
          "dataPointsByNameMap": {"asOfDate": {"value": "20261128"}, %s}}}}}}""".formatted(productId, dataPoints);
  }

  private static String vanEckDetails(String ticker, String domicile, String structure) {
    return """
        {"data": {"Ticker": "%s", "Values": [{"Title": "Domicile", "Value": "%s"},
          {"Title": "Product Structure", "Value": "%s"}]}, "blockId": 397109}""".formatted(ticker, domicile, structure);
  }

  private static String structure(String value) {
    return """
        {"productId": "251882", "componentsByNameMap": {"keyFundFacts": {"containersByNameMap": {"default": {
          "dataPointsByNameMap": {"productStructure": {"value": "%s"}}}}}}}""".formatted(value);
  }

  /** Writes a minimal workbook: strings go to the shared string table, numbers inline, null cells are omitted. */
  private static final class Sheet {
    private final List<String> shared = new ArrayList<>();
    private final StringBuilder rows = new StringBuilder();

    void row(int number, Object... cells) {
      rows.append("<row r=\"").append(number).append("\">");
      for (int c = 0; c < cells.length; c++) {
        String reference = (char) ('A' + c) + Integer.toString(number);
        if (cells[c] instanceof String text) {
          shared.add(text);
          rows.append("<c r=\"%s\" t=\"s\"><v>%d</v></c>".formatted(reference, shared.size() - 1));
        } else if (cells[c] instanceof Number value) {
          rows.append("<c r=\"%s\"><v>%s</v></c>".formatted(reference, value));
        }
      }
      rows.append("</row>");
    }

    byte[] xlsx() throws IOException {
      String ns = "xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"";
      StringBuilder strings = new StringBuilder("<sst " + ns + ">");
      shared.forEach(text -> strings.append("<si><t>").append(escape(text)).append("</t></si>"));
      strings.append("</sst>");
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      try (ZipOutputStream zip = new ZipOutputStream(out)) {
        put(zip, "[Content_Types].xml", "<Types/>");
        put(zip, "xl/sharedStrings.xml", strings.toString());
        put(zip, "xl/worksheets/sheet1.xml", "<worksheet " + ns + "><sheetData>" + rows + "</sheetData></worksheet>");
      }
      return out.toByteArray();
    }

    private static void put(ZipOutputStream zip, String name, String xml) throws IOException {
      zip.putNextEntry(new ZipEntry(name));
      zip.write(xml.getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }

    private static String escape(String text) {
      return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
  }
}
