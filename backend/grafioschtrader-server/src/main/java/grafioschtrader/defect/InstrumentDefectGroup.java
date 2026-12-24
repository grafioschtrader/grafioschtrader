package grafioschtrader.defect;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;

import grafioschtrader.reportviews.securitycurrency.ISecurityDataProviderUrls;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    An instrument with its defects, holding only what the instrument defects tab shows. The tab loads the instrument
    itself afresh before it opens the edit dialog.""")
public class InstrumentDefectGroup implements ISecurityDataProviderUrls {

  @Schema(description = "Identifier of the security or currency pair")
  public final Integer idSecuritycurrency;

  @Schema(description = "'S' for a security, 'C' for a currency pair")
  public final String dtype;

  @Schema(description = "Name of the security, or the currency pair in the form EUR/CHF")
  public final String name;

  @Schema(description = "ISIN of the security; null for a currency pair")
  public final String isin;

  @Schema(description = "Currency of the security, or the quote currency of a currency pair")
  public final String currency;

  @Schema(description = "Tenant of a private security; null for a public security or a currency pair")
  public final Integer idTenantPrivate;

  @Schema(description = "Ticker symbol of the security; null for a currency pair")
  public final String tickerSymbol;

  @Schema(description = "Hyperlink to the main trading place of the instrument")
  public final String stockexchangeLink;

  @Schema(description = "Hyperlink to the product of the security; null for a currency pair")
  public final String productLink;

  @Schema(description = "The defects of the instrument; empty when it has none")
  public final List<InstrumentDefect> defects;

  private boolean suggestionsAvailable;
  private String historicalUrl;
  private String intradayUrl;

  public InstrumentDefectGroup(Integer idSecuritycurrency, String dtype, String name, String isin, String currency,
      Integer idTenantPrivate, String tickerSymbol, String stockexchangeLink, String productLink,
      List<InstrumentDefect> defects) {
    this.idSecuritycurrency = idSecuritycurrency;
    this.dtype = dtype;
    this.name = name;
    this.isin = isin;
    this.currency = currency;
    this.idTenantPrivate = idTenantPrivate;
    this.tickerSymbol = tickerSymbol;
    this.stockexchangeLink = stockexchangeLink;
    this.productLink = productLink;
    this.defects = defects;
  }

  @Schema(description = """
      True when corrections can be requested for the defects of this instrument: this installation suggests an end of the
      security, or other GTNet instances can be asked about it""")
  public boolean isSuggestionsAvailable() {
    return suggestionsAvailable;
  }

  public void setSuggestionsAvailable(boolean suggestionsAvailable) {
    this.suggestionsAvailable = suggestionsAvailable;
  }

  @Override
  @Schema(description = """
      Link to the historical prices at the data provider of the history connector, as in the watchlist: "lazy" when the
      link is created on request, null without a usable connector.""")
  public String getHistoricalUrl() {
    return historicalUrl;
  }

  @Override
  public void setHistoricalUrl(String historicalUrl) {
    this.historicalUrl = historicalUrl;
  }

  @Override
  @Schema(description = """
      Link to the intraday prices at the data provider of the intraday connector, as in the watchlist: "lazy" when the
      link is created on request, null without a usable connector.""")
  public String getIntradayUrl() {
    return intradayUrl;
  }

  @Override
  public void setIntradayUrl(String intradayUrl) {
    this.intradayUrl = intradayUrl;
  }

  /** Not offered in the instrument defects tab. */
  @Override
  @JsonIgnore
  public String getDividendUrl() {
    return null;
  }

  @Override
  public void setDividendUrl(String dividendUrl) {
    // Not offered in the instrument defects tab.
  }

  /** Not offered in the instrument defects tab. */
  @Override
  @JsonIgnore
  public String getSplitUrl() {
    return null;
  }

  @Override
  public void setSplitUrl(String splitUrl) {
    // Not offered in the instrument defects tab.
  }
}
