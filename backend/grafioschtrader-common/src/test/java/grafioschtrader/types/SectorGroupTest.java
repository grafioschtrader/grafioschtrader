package grafioschtrader.types;

import static grafioschtrader.types.EconomicSector.ENERGY;
import static grafioschtrader.types.EconomicSector.MATERIALS;
import static grafioschtrader.types.EconomicSector.NON_EQUITY;
import static grafioschtrader.types.EconomicSector.SOVEREIGN;
import static grafioschtrader.types.EconomicSector.TECHNOLOGY;
import static grafioschtrader.types.EconomicSector.UNCLASSIFIED;
import static grafioschtrader.types.EconomicSector.UTILITIES;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The position report assigns a security to exactly one group even when it contains many sectors. */
class SectorGroupTest {

  @Test
  @DisplayName("A dedicated technology fund has one dominant sector, a broad world fund has none")
  void equityFunds() {
    assertEquals(SectorGroup.TECHNOLOGY, SectorGroup.dominant(Map.of(TECHNOLOGY, 1.0), 0.5));
    assertEquals(SectorGroup.DIVERSIFIED,
        SectorGroup.dominant(Map.of(TECHNOLOGY, 0.27, ENERGY, 0.25, MATERIALS, 0.24, UTILITIES, 0.24), 0.5));
  }

  @Test
  @DisplayName("The threshold is inclusive and a tie never qualifies")
  void uniqueMaximum() {
    assertEquals(SectorGroup.DIVERSIFIED, SectorGroup.dominant(Map.of(TECHNOLOGY, 0.5, ENERGY, 0.5), 0.5));
    assertEquals(SectorGroup.TECHNOLOGY,
        SectorGroup.dominant(Map.of(TECHNOLOGY, 0.5, ENERGY, 0.3, MATERIALS, 0.2), 0.5));
  }

  @Test
  @DisplayName("Sovereigns and residuals compete with business sectors and a missing profile is unclassified")
  void residuals() {
    assertEquals(SectorGroup.UNCLASSIFIED, SectorGroup.dominant(null, 0.5));
    assertEquals(SectorGroup.UNCLASSIFIED, SectorGroup.dominant(Map.of(TECHNOLOGY, 0.1, UNCLASSIFIED, 0.9), 0.5));
    assertEquals(SectorGroup.NON_EQUITY, SectorGroup.dominant(Map.of(TECHNOLOGY, 0.4, NON_EQUITY, 0.6), 0.5));
    assertEquals(SectorGroup.SOVEREIGN, SectorGroup.dominant(Map.of(TECHNOLOGY, 0.3, SOVEREIGN, 0.7), 0.5));
  }

  @Test
  @DisplayName("A short weight contributes to the denominator of the gross share")
  void signedProfile() {
    Map<EconomicSector, Double> weights = Map.of(TECHNOLOGY, 1.3, ENERGY, -0.3);
    assertEquals(SectorGroup.TECHNOLOGY, SectorGroup.dominant(weights, 0.8));
    assertEquals(SectorGroup.DIVERSIFIED, SectorGroup.dominant(weights, 0.85));
  }
}
