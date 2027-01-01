package grafioschtrader.gtnet;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Assetclass;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.gtnet.model.SubCategoryDetector;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SpecialInvestmentInstruments;

@DisplayName("Assignment of a local asset class to a security of a GTNet peer")
class AssetclassMatcherTest {

  private static final Assetclass UK = direct(1, "Aktien UK", "Stocks UK");
  private static final Assetclass IRELAND = direct(2, "Aktien Irland", "Stocks Ireland");
  private static final Assetclass USA = direct(3, "Aktien USA", "Stocks USA");
  private static final Assetclass NETHERLANDS = direct(4, "Aktien Niederlande", "Stocks  Netherlands");

  @Test
  @DisplayName("The same label wins over a similar one that comes first")
  void sameLabelIsExact() {
    assertMatch(peer("Aktien USA", "Stocks USA"), List.of(UK, IRELAND, USA), 3, "EXACT");
  }

  @Test
  @DisplayName("Another country with a similar label is proposed, but is not an exact match")
  void otherCountryIsOnlySimilar() {
    assertMatch(peer("Aktien USA", "Stocks USA"), List.of(IRELAND, UK), 1, "SIMILAR");
    assertMatch(peer("Aktien Kanada", "Stocks Canada"), List.of(UK, IRELAND), 2, "SIMILAR");
  }

  @Test
  @DisplayName("Case, extra white space and a different text in the other language do not matter")
  void spellingOfTheSameLabel() {
    assertMatch(peer("Aktien Holland", "stocks netherlands "), List.of(UK, NETHERLANDS), 4, "EXACT");
  }

  @Test
  @DisplayName("A sector does not become an exact match for a country")
  void sectorIsNotACountry() {
    SecurityGtnetLookupDTO dto = peer("Aktien Gesundheit", "Stocks Healthcare");
    AssetclassMatcher.match(dto, List.of(USA, UK));
    assertThat(dto.getMatchedAssetClassId()).isNotNull();
    assertThat(dto.getAssetClassMatchType()).isNotEqualTo("EXACT");
  }

  private static void assertMatch(SecurityGtnetLookupDTO dto, List<Assetclass> candidates, int idExpected,
      String matchType) {
    AssetclassMatcher.match(dto, candidates);
    assertThat(dto.getAssetClassMatchType()).isEqualTo(matchType);
    assertThat(dto.getMatchedAssetClassId()).isEqualTo(idExpected);
  }

  private static SecurityGtnetLookupDTO peer(String german, String english) {
    SecurityGtnetLookupDTO dto = new SecurityGtnetLookupDTO();
    dto.setSubCategoryNLS(Map.of("de", german, "en", english));
    dto.setSubCategoryScheme(SubCategoryDetector.detect(dto.getSubCategoryNLS()));
    return dto;
  }

  private static Assetclass direct(int id, String german, String english) {
    Assetclass assetclass = new Assetclass(AssetclassType.EQUITIES, SpecialInvestmentInstruments.DIRECT_INVESTMENT,
        german, english);
    assetclass.setIdAssetClass(id);
    return assetclass;
  }
}
