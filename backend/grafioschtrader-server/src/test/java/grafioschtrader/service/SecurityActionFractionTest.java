package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Cash settlement of the fractional units of an ISIN change, modelled on the merger of the Swisscanto ETF Precious
 * Metal Physical Gold A CHF into the ZKB Gold ETF: one old unit became 3.3529068604 new units, entered with the integer
 * ratio 100000000 : 335290686, and the fraction was paid out at CHF 456.06.
 */
class SecurityActionFractionTest {

  private static final int FROM = 100_000_000;
  private static final int TO = 335_290_686;
  private static final Double FRACTION_PRICE = 456.06;

  @Test
  @DisplayName("Ten old units leave 33 whole new units and a fraction worth the cash settlement of the bank")
  void mergerFraction() {
    // Units are double, as in SecurityActionService.createPair; 10 * TO in int arithmetic would overflow
    double converted = 10.0 * TO / FROM;

    double fraction = SecurityActionService.fractionToSettle(converted, FRACTION_PRICE);

    assertThat(converted - fraction).isEqualTo(33.0, within(1e-9));
    assertThat(fraction).isEqualTo(0.5290686, within(1e-9));
    assertThat(fraction * FRACTION_PRICE).isEqualTo(241.29, within(0.005));
  }

  @Test
  @DisplayName("Without a fraction price the fractional units are delivered and nothing is sold")
  void fractionsDelivered() {
    assertThat(SecurityActionService.fractionToSettle(33.5290686, null)).isZero();
  }

  @Test
  @DisplayName("Units that are whole within the rounding of the conversion have no fraction to sell")
  void wholeUnits() {
    assertThat(SecurityActionService.fractionToSettle(20.0, FRACTION_PRICE)).isZero();
    assertThat(SecurityActionService.fractionToSettle(3 * (1 / 3.0) * 30, FRACTION_PRICE)).isZero();
    assertThat(SecurityActionService.fractionToSettle(33.99999999999, FRACTION_PRICE)).isZero();
    assertThat(SecurityActionService.fractionToSettle(34.00000000001, FRACTION_PRICE)).isZero();
  }
}
