package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.IsinChangePriceSource;

/**
 * Price of the sale and purchase pair of an ISIN change, modelled on the merger of the Swisscanto gold ETF CH0044781232
 * into CH0139101601 on 23 October 2023: the old fund was last quoted on 18 October at CHF 1517.60, one old unit became
 * 3.3529068604 new units and the fraction was paid out at CHF 456.06.
 */
class IsinChangePairPriceTest {

  private static final LocalDate ACTION_DATE = LocalDate.of(2023, 10, 23);
  private static final LocalDate LAST_QUOTE_DATE = LocalDate.of(2023, 10, 18);
  private static final int FROM = 4_067_722;
  private static final int TO = 13_638_693;

  @Test
  @DisplayName("Merger without a quote on the action date: the pair is priced at the exchange value of the fraction")
  void fundMergerUsesExchangeValue() {
    SecurityAction action = action(456.06, "CHF");

    IsinChangePairPrice price = IsinChangePairPrice.resolve(action, SecurityActionTerms.of(action, List.of()),
        quote(LAST_QUOTE_DATE, 1517.60), false, 1.0, IsinChangePairPrice.sameCurrency(action)).orElseThrow();

    assertThat(price.source()).isEqualTo(IsinChangePriceSource.FRACTION_EXCHANGE_VALUE);
    assertThat(price.price()).isEqualTo(1529.1267, within(0.0001));
    assertThat(price.quoteDate()).isNull();
    // The purchase of the new fund, priced as in SecurityActionService.createPair, lands on the fraction price
    assertThat(price.price() * FROM / TO).isEqualTo(456.06, within(1e-6));
  }

  @Test
  @DisplayName("A close on the action date wins over the exchange value and is converted to the traded share basis")
  void closeOnActionDateWins() {
    SecurityAction action = action(456.06, "CHF");

    IsinChangePairPrice price = IsinChangePairPrice.resolve(action, SecurityActionTerms.of(action, List.of()),
        quote(ACTION_DATE, 760.0), true, 2.0, IsinChangePairPrice.sameCurrency(action)).orElseThrow();

    assertThat(price.source()).isEqualTo(IsinChangePriceSource.CLOSE_ON_ACTION_DATE);
    assertThat(price.price()).isEqualTo(1520.0);
    assertThat(price.quoteDate()).isEqualTo(ACTION_DATE);
  }

  @Test
  @DisplayName("Without a usable fraction price, a history that ended before the action date gives its last close")
  void endedHistoryUsesLastClose() {
    // The fraction price is in the currency of the new security and cannot price old units traded in another one
    SecurityAction action = action(456.06, "EUR");

    IsinChangePairPrice price = IsinChangePairPrice.resolve(action, SecurityActionTerms.of(action, List.of()),
        quote(LAST_QUOTE_DATE, 1517.60), false, 1.0, IsinChangePairPrice.sameCurrency(action)).orElseThrow();

    assertThat(price.source()).isEqualTo(IsinChangePriceSource.LAST_CLOSE_BEFORE);
    assertThat(price.price()).isEqualTo(1517.60);
    assertThat(price.quoteDate()).isEqualTo(LAST_QUOTE_DATE);
  }

  @Test
  @DisplayName("A gap on the action date in a history that continues afterwards has no price")
  void gapInContinuingHistoryHasNoPrice() {
    SecurityAction action = action(null, "CHF");

    Optional<IsinChangePairPrice> price = IsinChangePairPrice.resolve(action, SecurityActionTerms.of(action, List.of()),
        quote(LAST_QUOTE_DATE, 1517.60), true, 1.0, IsinChangePairPrice.sameCurrency(action));

    assertThat(price).isEmpty();
  }

  private static SecurityAction action(Double fractionPrice, String currencyNew) {
    SecurityAction action = new SecurityAction();
    action.setActionDate(ACTION_DATE);
    action.setFromFactor(FROM);
    action.setToFactor(TO);
    action.setFractionPrice(fractionPrice);
    action.setSecurityOld(security("CHF"));
    action.setSecurityNew(security(currencyNew));
    return action;
  }

  private static Security security(String currency) {
    Security security = new Security();
    security.setCurrency(currency);
    return security;
  }

  private static Historyquote quote(LocalDate date, double close) {
    Historyquote quote = new Historyquote(1, HistoryquoteCreateType.CONNECTOR_CREATED, date);
    quote.setClose(close);
    return quote;
  }
}
