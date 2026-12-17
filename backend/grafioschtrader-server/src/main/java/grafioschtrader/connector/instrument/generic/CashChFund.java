package grafioschtrader.connector.instrument.generic;

import java.time.LocalDate;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import tools.jackson.databind.JsonNode;

/**
 * Restrictions that the generic field mappings cannot express. A valid Swiss ISIN may have both an exchange price and a
 * fund valuation. Only the CHF fund listing is eligible, including for a probe or a manually entered key.
 */
public final class CashChFund {
  public static final String SHORT_ID = "cashch";
  public static final String ID = BaseFeedConnector.ID_PREFIX + SHORT_ID;
  private static final String SUFFIX = "-393-1";

  private CashChFund() {
  }

  /** Limits the search to a selected, non-exchange-traded Swiss fund with market values. */
  public static boolean eligible(String isin, String currency, Stockexchange exchange, AssetclassType category,
      SpecialInvestmentInstruments instrument) {
    return instrument == SpecialInvestmentInstruments.MUTUAL_FUND && category != null
        && category != AssetclassType.REAL_ESTATE && "CHF".equals(currency) && exchange != null
        && "CH".equals(exchange.getCountryCode()) && !exchange.isSecondaryMarket() && !exchange.isNoMarketValue()
        && (exchange.getMic() == null || exchange.getMic().isBlank())
        && GenericUrlExtensionTemplate.swissValor(isin) != null;
  }

  /** Also guard changes to the exchange settings after prices have been downloaded. */
  public static void checkSharing(Security security) {
    if ((ID.equals(security.getIdConnectorHistory()) || ID.equals(security.getIdConnectorIntra()))
        && (security.isGtNetHistoricalSend() || security.isGtNetLastpriceSend())) {
      throw new DataViolationException("name", "gt.gtnet.exchange.cashch", new Object[] { security.getName() });
    }
  }

  static void checkRequest(String ticker, Security security) {
    require(ticker != null && ticker.matches("[1-9][0-9]{0,8}-393-1"), "listing key");
    if (security != null) {
      require(security.getAssetClass() != null
          && eligible(security.getIsin(), security.getCurrency(), security.getStockexchange(),
              security.getAssetClass().getCategoryType(), security.getAssetClass().getSpecialInvestmentInstrument()),
          "fund market or currency");
      require(ticker.equals(GenericUrlExtensionTemplate.swissValor(security.getIsin()) + SUFFIX), "ISIN");
      require(!security.isGtNetHistoricalSend() && !security.isGtNetLastpriceSend(), "GTNet sharing enabled");
    }
  }

  static void checkResponse(JsonNode root, String ticker, boolean history) {
    JsonNode errors = root.path("errors");
    require(errors.isMissingNode() || errors.isNull() || errors.isArray() && errors.isEmpty(), "GraphQL errors");
    JsonNode instrument;
    if (history) {
      instrument = root.at("/data/integration/solid/chart/timeserie");
      require(ticker.equals(instrument.path("listingKey").asString("")) && instrument.path("prices").isArray(),
          "history listing or prices");
    } else {
      JsonNode edges = root.at("/data/quoteList/quoteList/edges");
      require(edges.isArray() && edges.size() == 1, "expected one quote");
      instrument = edges.get(0).path("node");
      require(ticker.equals(instrument.path("instrumentKey").asString(""))
          && "SWF".equals(instrument.path("market").asString("")) && "CHF".equals(instrument.path("mCur").asString("")),
          "quote listing, market or currency");
    }
    String valor = GenericUrlExtensionTemplate.swissValor(instrument.path("isin").asString(""));
    require(valor != null && ticker.equals(valor + SUFFIX), "returned ISIN");
  }

  static void checkDate(String value, LocalDate date, LocalDate from, LocalDate to) {
    require(date != null && (date.toString().equals(value) || (date + "T00:00:00Z").equals(value))
        && !date.isBefore(from) && !date.isAfter(to), "valuation date");
  }

  private static void require(boolean valid, String detail) {
    if (!valid) {
      throw new IllegalArgumentException("cash.ch: " + detail);
    }
  }
}
