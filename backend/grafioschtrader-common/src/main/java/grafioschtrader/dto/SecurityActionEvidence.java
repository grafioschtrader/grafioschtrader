package grafioschtrader.dto;

import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.BaseConstants;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    A public source that states a step. The three quotations were copied by GT from the text of the source; at
    most the lines were named by a language model. Whether the publisher can be trusted is for the administrator to decide.""")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SecurityActionEvidence(@Schema(description = "Address of the source after redirects") String url,
    String title,
    @Schema(description = "When GT read the source, UTC") @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND) LocalDateTime retrievedAt,
    @Schema(description = "Page of a PDF document that names the identifiers") Integer page,
    @Schema(description = "Quotation that names the securities") String identifiers,
    @Schema(description = "Quotation that states the effective date") String date,
    @Schema(description = "Quotation that states the ratio or the cash amount") String terms,
    @Schema(description = "The source mentions that fractional units are settled in cash") boolean fractionsInCash) {
}
