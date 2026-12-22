package grafioschtrader.connector.sector;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.config.FeatureConfig;
import grafioschtrader.connector.sector.IssuerCompositionConnector.Rejection;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.sector.CommodityCalculator;
import grafioschtrader.sector.CommodityMappings;
import grafioschtrader.sector.SectorCalculation.CommodityKey;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.WeightUnit;

/** Responses recorded on 2026-12-20, reduced to the fields used by the commodity connectors. */
class CommodityConnectorTest {
  private static String fixture(String name) throws IOException {
    try (var stream = CommodityConnectorTest.class.getResourceAsStream("/sector/commodity/" + name)) {
      return new String(stream.readAllBytes(), UTF_8);
    }
  }

  @Test
  @DisplayName("Synthetic L&G index tables need no basket link and duplicated sectors count only once")
  void landg() throws Exception {
    String html = fixture("landg-all.html");
    var answer = LandgCompositionConnector.parseCommodity(html, "3122", SectorMatchMethod.ISIN);
    assertThat(answer.replication()).isEqualTo(Replication.SYNTHETIC);
    assertThat(answer.asOfDate()).isEqualTo(LocalDate.of(2026, 11, 30));
    assertThat(answer.unit()).isEqualTo(WeightUnit.PERCENT);
    var data = (CommodityContent) answer.content();
    assertThat(data.groupWeights()).hasSize(6).contains(new RawCommodityWeight("Unclassified", 1.4));
    assertThat(data.typeWeights()).hasSize(10).contains(new RawCommodityWeight("Live Cattle", 3.4));
    var fallback = LandgCompositionConnector.parseCommodity(html.replace("top10Holdings", "otherTab"), "3122",
        SectorMatchMethod.ISIN);
    assertThat(((CommodityContent) fallback.content()).typeWeights()).hasSize(9).extracting(RawCommodityWeight::key)
        .doesNotContain("Other");
    String changed = html.replaceFirst("(?s)(Live Cattle.*?asAtDate.*?2026)-11-30", "$1-10-31");
    var mismatch = LandgCompositionConnector.parseCommodity(changed, "3122", SectorMatchMethod.ISIN);
    assertThat(((CommodityContent) mismatch.content()).typeWeights()).isEmpty();
  }

  @Test
  @DisplayName("Ex-Agriculture reconciles 22.4% to the 22.3% parent and keeps unspecified crude oil distinct")
  void exAgriculture() throws Exception {
    var answer = LandgCompositionConnector.parseCommodity(fixture("landg-ex-agriculture.html"), "9006",
        SectorMatchMethod.ISIN);
    var mappings = new CommodityMappings(
        Map.of("precious metals", CommodityGroup.PRECIOUS_METALS, "energy", CommodityGroup.ENERGY, "industrial metals",
            CommodityGroup.INDUSTRIAL_METALS),
        Map.of("gold", CommodityType.GOLD, "silver", CommodityType.SILVER, "crude oil", CommodityType.CRUDE_OIL));
    var weights = CommodityCalculator.calculate(answer, mappings, null).distribution().commodityWeights();
    assertThat(weights.get(new CommodityKey(CommodityGroup.PRECIOUS_METALS, CommodityType.GOLD)).weight())
        .isCloseTo(0.182 * 22.3 / 22.4, within(1e-12));
    assertThat(weights.get(new CommodityKey(CommodityGroup.ENERGY, CommodityType.CRUDE_OIL)).weight()).isCloseTo(0.095,
        within(1e-12));
  }

  @Test
  @DisplayName("Unknown thematic groups, empty index and missing tab have distinct diagnostics")
  void landgUnavailable() throws Exception {
    var energy = LandgCompositionConnector.parseCommodity(fixture("landg-new-energy.html"), "9005",
        SectorMatchMethod.ISIN);
    var result = CommodityCalculator.calculate(energy, CommodityMappings.EMPTY, null);
    assertThat(result.outcome()).isEqualTo(SectorOutcome.INSUFFICIENT);
    assertThat(result.unmapped()).anyMatch(key -> key.key().equals("critical metals"));
    String html = fixture("landg-neutral.html");
    var empty = LandgCompositionConnector.parseCommodity(html, "14683", SectorMatchMethod.ISIN);
    assertThat(empty.outcome()).isEqualTo(SectorOutcome.INSUFFICIENT);
    assertThat(empty.replication()).isEqualTo(Replication.SYNTHETIC);
    assertThatThrownBy(() -> LandgCompositionConnector.parseCommodity(html.replace("sector", "changed"), "14683",
        SectorMatchMethod.ISIN)).isInstanceOfSatisfying(Rejection.class,
            e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.STRUCTURE_CHANGED));
  }

  @Test
  @DisplayName("DBC excludes all synthetic offsets and cash, while PDBC has no usable futures")
  void invesco() throws Exception {
    String dbc = fixture("invesco-dbc.json");
    var answer = InvescoCompositionConnector.parseFutures(dbc, "46138B103", SectorMatchMethod.ISIN);
    assertThat(answer.asOfDate()).isEqualTo(LocalDate.of(2026, 12, 17));
    assertThat(answer.replication()).isEqualTo(Replication.UNKNOWN);
    var futures = ((CommodityContent) answer.content()).futuresPositions();
    assertThat(futures).hasSize(28).contains(new RawCommodityPosition("ICE Brent Crude Oil Future", 12.365104));
    assertThat(futures.stream().mapToDouble(RawCommodityPosition::weight).sum()).isCloseTo(93.247222, within(1e-9));
    assertThatThrownBy(() -> InvescoCompositionConnector.parseFutures(fixture("invesco-pdbc.json"), "46090F100",
        SectorMatchMethod.ISIN)).isInstanceOfSatisfying(Rejection.class,
            e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.INSUFFICIENT));
    assertThatThrownBy(() -> InvescoCompositionConnector.parseFutures(dbc, "46090F100", SectorMatchMethod.ISIN))
        .isInstanceOfSatisfying(Rejection.class,
            e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.NOT_FOUND));
  }

  @Test
  @DisplayName("SIX supplies the verified underlying verbatim, including the index's trailing space")
  void six() throws Exception {
    assertThat(SixCommodityConnector.valorId(fixture("six-movie.json"), "CH0139101593")).isEqualTo("CH0139101593CHF4");
    check(SixCommodityConnector.parse(fixture("six-CH0139101593.json"), "CH0139101593"), "physical gold",
        Replication.PHYSICAL);
    check(SixCommodityConnector.parse(fixture("six-CH0116015352.json"), "CH0116015352"),
        "CMCI WTI Crude Oil hedged CHF Total Return", Replication.SYNTHETIC);
    var basket = SixCommodityConnector.parse(fixture("six-LU1829218749.json"), "LU1829218749");
    check(basket, "Bloomberg Energy and Metals Equal-Weighted Total Return Ind ", Replication.SYNTHETIC);
    assertThat(CommodityCalculator.calculate(basket, CommodityMappings.EMPTY, null).unmapped()).isEmpty();
  }

  @Test
  @DisplayName("justETF removes hedging and world suffixes and rejects a redirect to search")
  void justEtf() throws Exception {
    check(JustEtfCommodityConnector.parse(fixture("just-CH0104136285.html"), "CH0104136285"), "Precious Metals, Gold",
        Replication.UNKNOWN);
    check(JustEtfCommodityConnector.parse(fixture("just-CH0109967908.html"), "CH0109967908"), "Commodities, Energy",
        Replication.UNKNOWN);
    assertThatThrownBy(() -> JustEtfCommodityConnector.parse(fixture("just-US78463V1070.html"), "US78463V1070"))
        .isInstanceOfSatisfying(Rejection.class,
            e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.NOT_FOUND));
  }

  @Test
  @DisplayName("extraETF prefers the commodity, falls back to the class and distinguishes an empty response")
  void extraEtf() throws Exception {
    check(ExtraEtfCommodityConnector.parse(fixture("extra-CH0109967858.json"), "CH0109967858"), "Öl",
        Replication.SYNTHETIC);
    check(ExtraEtfCommodityConnector.parse(fixture("extra-IE00BF0BCP69.json"), "IE00BF0BCP69"), "Diversifiziert",
        Replication.SYNTHETIC);
    assertThatThrownBy(() -> ExtraEtfCommodityConnector.parse(fixture("extra-LU0259321452.json"), "LU0259321452"))
        .isInstanceOfSatisfying(Rejection.class,
            e -> assertThat(e.answer().outcome()).isEqualTo(SectorOutcome.NOT_FOUND));
  }

  private static void check(CompositionAnswer answer, String label, Replication replication) {
    assertThat(answer.content()).isEqualTo(CommodityContent.single(label));
    assertThat(answer.replication()).isEqualTo(replication);
    assertThat(answer.asOfDate()).isNull();
  }

  @Test
  @DisplayName("Only public commodity funds reach the matching issuer dataset and eligible directories")
  void eligibility() throws Exception {
    var features = new FeatureConfig();
    features.setSector(true);
    var sources = new SectorSources(features, () -> Set.of("INVESCO", "LANDG", "SIX", "JUST_ETF"));
    var fund = new Security();
    fund.setAssetClass(
        new Assetclass(AssetclassType.COMMODITIES, SpecialInvestmentInstruments.ETF, "Rohstoffe", "Commodities"));
    fund.setIsin("US46138B1035");
    fund.setProductLink("https://www.invesco.com/us/etfs/dbc");
    var invesco = new InvescoCompositionConnector(sources, 10000);
    assertThat(invesco.supports(fund, null, "commodity")).isTrue();
    var config = new SecuritySectorConfig();
    config.setIssuerSource(SectorSource.INVESCO);
    config.setIssuerRef(fund.getIsin());
    fund.setProductLink(null);
    assertThat(invesco.reference(fund, config).method()).isEqualTo(SectorMatchMethod.ISSUER_REF);
    assertThat(invesco.supports(fund, config, "commodity")).isTrue();
    assertThat(invesco.load(fund, null, "holdings").outcome()).isEqualTo(SectorOutcome.SKIPPED);
    assertThat(new JustEtfCommodityConnector(sources, 1).supports(fund, null)).isFalse();
    assertThat(new SixCommodityConnector(sources, 1).supports(fund, null)).isTrue();
    assertThat(new ExtraEtfCommodityConnector(sources, 1).isAvailable()).isFalse();
    assertThat(new EulerpoolCompositionConnector(null, sources).supports(fund, null)).isFalse();
    assertThat(new YahooCompositionConnector(null, sources).supports(fund, null)).isFalse();
    fund.setIsin("IE00BF0BCP69");
    assertThat(invesco.supports(fund, config, "commodity")).isFalse();
    config.setIssuerSource(SectorSource.LANDG);
    config.setIssuerRef(fund.getIsin());
    var landg = new LandgCompositionConnector(sources, 1);
    assertThat(landg.supports(fund, config, "commodity")).isTrue();
    assertThat(landg.supports(fund, config, "holdings")).isFalse();
    fund.setIdTenantPrivate(42);
    assertThat(landg.load(fund, config, "commodity").outcome()).isEqualTo(SectorOutcome.SKIPPED);
    assertThat(new SixCommodityConnector(sources, 1).supports(fund, null)).isFalse();
  }
}
