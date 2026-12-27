package grafioschtrader.defect;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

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
  private boolean venuesAvailable;
  private Boolean researchable;
  private DefectResearchBlock researchBlock;
  private DefectResearchState research;
  private DefectSolution solution;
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

  @Schema(description = """
      True when the trading venues of this instrument can be requested: a public security with a valid ISIN and a
      defective price connector""")
  public boolean isVenuesAvailable() {
    return venuesAvailable;
  }

  public void setVenuesAvailable(boolean venuesAvailable) {
    this.venuesAvailable = venuesAvailable;
  }

  @Schema(description = """
      True when an administrator can have the cause of the defects researched: a public security with a valid ISIN and a
      defective connector, without a recorded successor and without an open hint to a security action. Only an
      administrator gets this field.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public Boolean getResearchable() {
    return researchable;
  }

  @Schema(description = """
      Why the cause cannot be researched, missing when it can. Only an administrator gets this field.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public DefectResearchBlock getResearchBlock() {
    return researchBlock;
  }

  /**
   * Sets whether the cause can be researched.
   *
   * @param researchBlock the reason against it, null when it can be researched
   */
  public void setResearchBlock(DefectResearchBlock researchBlock) {
    this.researchBlock = researchBlock;
    researchable = researchBlock == null;
  }

  @Schema(description = """
      State of the researches into the cause of the defects, missing when there was none. Only an administrator gets
      this field.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public DefectResearchState getResearch() {
    return research;
  }

  public void setResearch(DefectResearchState research) {
    this.research = research;
  }

  @Schema(description = """
      The known way to repair the instrument, missing when there is none. A security action, a hint to one and an end
      are given only to an administrator.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public DefectSolution getSolution() {
    return solution;
  }

  public void setSolution(DefectSolution solution) {
    this.solution = solution;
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
