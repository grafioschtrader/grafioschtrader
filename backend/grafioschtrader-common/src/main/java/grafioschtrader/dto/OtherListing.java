package grafioschtrader.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    A security as a data provider lists it when it answers a request for an ISIN with another one. That usually means
    that the ISIN was replaced, for example by a reverse split. It is a statement of the provider and proves nothing,
    and changes of the ISIN in between may be missing.""")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OtherListing(@Schema(description = "Id of the data provider") String provider,
    @Schema(description = "The ISIN the provider lists the security under") String isin,
    @Schema(description = "Ticker symbol at the home exchange, null when the provider names none") String symbol,
    @Schema(description = "Name of the security at the provider") String name,
    @Schema(description = "Page of the provider on the security, null when it names none") String url) {
}
