package grafioschtrader.defect;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    A defective public security that is probably no longer traded, with the ends it could get. Nobody holds it""")
public record EndProposalRow(@Schema(description = "Identifier of the security") Integer idSecuritycurrency,
    @Schema(description = "Name of the security") String name,
    @Schema(description = "ISIN of the security") String isin,
    @Schema(description = "Currency of the security") String currency,
    @Schema(description = "Name of the stock exchange of the security") String stockexchangeName,
    @Schema(description = """
        Day of the last price a connector delivered, null when there was
        none""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate lastSuccessDate,
    @Schema(description = """
        UTC time at which the other instances were asked, null for an end this installation has derived
        itself""") @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME) LocalDateTime checkedAt,
    @Schema(description = "Whether the only option is recommended, because nothing speaks against it") boolean recommended,
    @Schema(description = "The possible ends, the latest first") List<EndOption> options) {
}
