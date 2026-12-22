package grafioschtrader.types;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The sector vocabulary must classify all debt, even when the business sector is missing. */
class BondIssuerTypeTest {
  @Test
  @DisplayName("Only business sectors and explicitly corporate debt imply corporate issuers")
  void issuerTypes() {
    for (EconomicSector sector : EconomicSector.values()) {
      BondIssuerType expected = switch (sector) {
      case SOVEREIGN -> BondIssuerType.SOVEREIGN;
      case GOVERNMENT_RELATED -> BondIssuerType.GOVERNMENT_RELATED;
      case CORPORATE_UNSPECIFIED, ENERGY, MATERIALS, INDUSTRIALS, CONSUMER_CYCLICAL, CONSUMER_DEFENSIVE, HEALTH_CARE, FINANCIALS, TECHNOLOGY, COMMUNICATION, UTILITIES, REAL_ESTATE -> BondIssuerType.CORPORATE;
      case NON_EQUITY, UNCLASSIFIED -> BondIssuerType.UNKNOWN;
      };
      assertEquals(expected, BondIssuerType.of(sector), sector.name());
    }
    assertEquals(BondIssuerType.UNKNOWN, BondIssuerType.of(null));
  }
}
