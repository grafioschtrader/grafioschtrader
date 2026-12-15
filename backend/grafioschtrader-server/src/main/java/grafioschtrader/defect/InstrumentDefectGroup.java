package grafioschtrader.defect;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    An instrument with its defects, holding only what the instrument defects tab shows. The tab loads the instrument
    itself afresh before it opens the edit dialog.""")
public class InstrumentDefectGroup {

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

  @Schema(description = "The defects of the instrument; empty when it has none")
  public final List<InstrumentDefect> defects;

  public InstrumentDefectGroup(Integer idSecuritycurrency, String dtype, String name, String isin, String currency,
      Integer idTenantPrivate, String tickerSymbol, List<InstrumentDefect> defects) {
    this.idSecuritycurrency = idSecuritycurrency;
    this.dtype = dtype;
    this.name = name;
    this.isin = isin;
    this.currency = currency;
    this.idTenantPrivate = idTenantPrivate;
    this.tickerSymbol = tickerSymbol;
    this.defects = defects;
  }
}
