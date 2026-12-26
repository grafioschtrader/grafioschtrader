package grafioschtrader.connector.instrument.generic;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.Optional;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.GlobalConstants;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.dto.SecurityBaseDataDto;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import tools.jackson.databind.JsonNode;

/**
 * Checks of the cash.ch connector that the generic field mappings cannot express. A listing key consists of the Swiss
 * security number, the market and the currency, e.g. {@code 46852522-4-1} for a share on SIX in CHF. cash.ch answers an
 * unknown key with an empty listing instead of an error, and a fund may have both an exchange price and a net asset
 * value (NAV), so the listing of every answer is compared with the request.
 */
public final class CashCh {
  public static final String SHORT_ID = "cashch";
  public static final String ID = BaseFeedConnector.ID_PREFIX + SHORT_ID;
  private static final String KEY_PATTERN = "[1-9][0-9]{0,11}-[1-9][0-9]{0,6}-[1-9][0-9]{0,3}";
  private static final String NAV_MARKET = "-393-";
  private static final String SIX_MARKET = "-4-";
  /** Verified currency numbers of a listing key. Other currencies are not checked. */
  private static final Map<String, String> CURRENCY_NUMBERS = Map.of("CHF", "1", "USD", "333", "EUR", "814");

  private CashCh() {
  }

  /** Limits the net asset value to a non-exchange-traded Swiss fund with market values. */
  public static boolean isNavEligible(String isin, String currency, Stockexchange exchange, AssetclassType category,
      SpecialInvestmentInstruments instrument) {
    return instrument == SpecialInvestmentInstruments.MUTUAL_FUND && category != null
        && category != AssetclassType.REAL_ESTATE && "CHF".equals(currency) && exchange != null
        && "CH".equals(exchange.getCountryCode()) && !exchange.isSecondaryMarket() && !exchange.isNoMarketValue()
        && (exchange.getMic() == null || exchange.getMic().isBlank())
        && GenericUrlExtensionTemplate.swissValor(isin) != null;
  }

  /** Tells whether the last price of the instrument is a net asset value of cash.ch, which has no previous close. */
  public static boolean isNavIntraday(Securitycurrency<?> securitycurrency) {
    return ID.equals(securitycurrency.getIdConnectorIntra()) && isNav(securitycurrency.getUrlIntraExtend());
  }

  private static boolean isNav(String listingKey) {
    return listingKey != null && listingKey.contains(NAV_MARKET);
  }

  /** Also guard changes to the exchange settings after prices have been downloaded. */
  public static void checkSharing(Security security) {
    if ((ID.equals(security.getIdConnectorHistory()) || ID.equals(security.getIdConnectorIntra()))
        && (security.isGtNetHistoricalSend() || security.isGtNetLastpriceSend())) {
      throw new DataViolationException("name", "gt.gtnet.exchange.cashch", new Object[] { security.getName() });
    }
  }

  /**
   * Builds the listing key for the security lookup: that of SIX for a security traded there, otherwise the one of the
   * endpoint rule, which stands for the net asset value and applies only without a MIC. The market numbers of other
   * exchanges cannot be derived.
   */
  static Optional<String> deriveListingKey(String navTemplate, SecurityBaseDataDto baseData) {
    if (baseData.mic() == null) {
      return GenericUrlExtensionTemplate.apply(navTemplate, baseData);
    }
    String valor = GenericUrlExtensionTemplate.swissValor(baseData.isin());
    String currencyNumber = baseData.currency() == null ? null : CURRENCY_NUMBERS.get(baseData.currency());
    return GlobalConstants.STOCK_EX_MIC_SIX.equals(baseData.mic()) && valor != null && currencyNumber != null
        ? Optional.of(valor + SIX_MARKET + currencyNumber)
        : Optional.empty();
  }

  static void checkRequest(String listingKey, Security security) {
    require(listingKey != null && listingKey.matches(KEY_PATTERN), "listing key");
    if (security != null) {
      require(matchesCurrency(listingKey, security.getCurrency()), "currency");
      require(matchesSwissIsin(listingKey, security.getIsin()), "ISIN");
      require(!isNav(listingKey) || security.getAssetClass() != null
          && isNavEligible(security.getIsin(), security.getCurrency(), security.getStockexchange(),
              security.getAssetClass().getCategoryType(), security.getAssetClass().getSpecialInvestmentInstrument()),
          "fund market or currency");
      require(!security.isGtNetHistoricalSend() && !security.isGtNetLastpriceSend(), "GTNet sharing enabled");
    }
  }

  static void checkResponse(JsonNode root, String listingKey, Security security, boolean history) {
    JsonNode errors = root.path("errors");
    require(errors.isMissingNode() || errors.isNull() || errors.isArray() && errors.isEmpty(), "GraphQL errors");
    JsonNode instrument;
    if (history) {
      instrument = root.at("/data/integration/solid/chart/timeserie");
      require(listingKey.equals(text(instrument, "listingKey")) && instrument.path("prices").isArray(),
          "history listing or prices");
    } else {
      JsonNode edges = root.at("/data/quoteList/quoteList/edges");
      require(edges.isArray() && edges.size() == 1, "expected one quote");
      instrument = edges.get(0).path("node");
      require(
          listingKey.equals(text(instrument, "instrumentKey")) && matchesCurrency(listingKey, text(instrument, "mCur"))
              && (!isNav(listingKey) || "SWF".equals(text(instrument, "market"))),
          "quote listing, market or currency");
    }
    checkReturnedIsin(text(instrument, "isin"), text(instrument, history ? "name" : "mName"), listingKey, security);
  }

  /**
   * An unknown listing has neither an ISIN nor a name. US listings have a name but no ISIN, whereas the ISIN of a Swiss
   * security is always delivered.
   */
  private static void checkReturnedIsin(String isin, String name, String listingKey, Security security) {
    String expected = security == null ? null : security.getIsin();
    if (isin == null) {
      require(name != null && !isNav(listingKey) && GenericUrlExtensionTemplate.swissValor(expected) == null,
          "unknown listing");
    } else {
      require((expected == null || expected.isBlank() || expected.equals(isin)) && matchesSwissIsin(listingKey, isin),
          "returned ISIN");
    }
  }

  static void checkDate(String value, LocalDate date, LocalDate from, LocalDate to) {
    require(date != null && (date.toString().equals(value) || (date + "T00:00:00Z").equals(value))
        && !date.isBefore(from) && !date.isAfter(to), "price date");
  }

  /** cash.ch lists the running trading day like a completed one, although its closing price is not known yet. */
  static boolean isRunningTradingDay(LocalDate date, Security security, ZonedDateTime now) {
    Stockexchange exchange = security == null ? null : security.getStockexchange();
    if (exchange == null || exchange.getTimeZone() == null || exchange.getTimeClose() == null
        || isNav(security.getUrlHistoryExtend())) {
      return false;
    }
    ZonedDateTime local = now.withZoneSameInstant(ZoneId.of(exchange.getTimeZone()));
    return date.equals(local.toLocalDate()) && local.toLocalTime().isBefore(exchange.getTimeClose());
  }

  private static boolean matchesCurrency(String listingKey, String currency) {
    String number = listingKey.substring(listingKey.lastIndexOf('-') + 1);
    String expected = currency == null ? null : CURRENCY_NUMBERS.get(currency);
    return expected == null ? !CURRENCY_NUMBERS.containsValue(number) : expected.equals(number);
  }

  /** The security number of a Swiss ISIN is part of the listing key; that of a foreign ISIN cannot be derived. */
  private static boolean matchesSwissIsin(String listingKey, String isin) {
    String valor = GenericUrlExtensionTemplate.swissValor(isin);
    return valor == null || listingKey.startsWith(valor + "-");
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.path(field);
    return value.isString() && !value.asString().isBlank() ? value.asString() : null;
  }

  private static void require(boolean valid, String detail) {
    if (!valid) {
      throw new IllegalArgumentException("cash.ch: " + detail);
    }
  }
}
