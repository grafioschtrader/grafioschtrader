package grafioschtrader.connector.instrument.generic;

import com.fasterxml.jackson.annotation.JsonProperty;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The instruments a draft is tried with. A connector can serve securities and currency pairs, so there is one case for
 * each; an endpoint without a case stays unchecked.
 */
@Schema(description = "The instruments the draft is tried with; an endpoint without a matching case is not checked")
public record ConnectorTestCase(@JsonProperty(required = false) SecurityCase security,
    @JsonProperty(required = false) CurrencyCase currency,
    @JsonProperty(required = false) @Schema(description = """
        First day of the history as yyyy-MM-dd. Leave it out to see how far back the provider goes""") String fromDate) {

  @Schema(description = "The security for the endpoints with instrumentType SECURITY")
  public record SecurityCase(
      @JsonProperty(required = false) @Schema(description = "URL extension of the history, which becomes {ticker}") String historyExtension,
      @JsonProperty(required = false) @Schema(description = "URL extension of the last price, default historyExtension") String intraExtension,
      @JsonProperty(required = false) @Schema(description = """
          Id of the same security in GT, found with find_instrument. GT then compares the closing prices with its \
          own""") Integer idSecuritycurrency) {
  }

  @Schema(description = "The currency pair for the endpoints with instrumentType CURRENCY")
  public record CurrencyCase(
      @JsonProperty(required = false) @Schema(description = "URL extension of the history, only for URL_EXTEND") String historyExtension,
      @JsonProperty(required = false) @Schema(description = "URL extension of the last price, default historyExtension") String intraExtension,
      @JsonProperty(required = false) @Schema(description = "ISO code of the base currency, for example EUR") String fromCurrency,
      @JsonProperty(required = false) @Schema(description = "ISO code of the quote currency, for example CHF") String toCurrency,
      @JsonProperty(required = false) @Schema(description = """
          Id of the same currency pair in GT. GT then compares the closing prices with its own""") Integer idSecuritycurrency) {
  }
}
