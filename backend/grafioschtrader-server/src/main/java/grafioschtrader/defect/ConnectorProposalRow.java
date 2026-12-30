package grafioschtrader.defect;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.DefectCause;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    A defective connector of a public security or of a currency pair with the connectors that could replace it""")
public record ConnectorProposalRow(
    @Schema(description = "Identifier of the security or currency pair") Integer idSecuritycurrency,
    @Schema(description = "S for a security, C for a currency pair") String dtype,
    @Schema(description = "Name of the security or currency pair") String name,
    @Schema(description = "ISIN of the security, null for a currency pair") String isin,
    @Schema(description = "Currency of the prices") String currency,
    @Schema(description = "Name of the stock exchange, null for a currency pair") String stockexchangeName,
    @Schema(description = "Column of the defective field") String field,
    @Schema(description = "Cause of the defect") DefectCause cause, @Schema(description = """
        Last day the field still worked, null when nothing was
        ever loaded""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate lastSuccessDate,
    @Schema(description = """
        UTC time of the search, null when none has been
        made""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT) LocalDateTime checkedAt,
    @Schema(description = """
        Whether saving creates a change request, because the caller may not edit the security""") boolean changeRequest,
    @Schema(description = """
        Whether the first option is recommended: its data agree with the stored ones or with another
        connector, or replace prices stored in another currency with an address another instance uses, and
        nothing better than a connector is known""") boolean recommended, @Schema(description = """
        What repairs the security instead of a connector: SECURITY_ACTION, END or LISTING, null when nothing is
        known. Only an administrator gets this""") DefectSolutionKind preferred, @Schema(description = """
        The connectors that delivered data, the most suitable one first""") List<ConnectorOption> options,
    @Schema(description = """
        Other distribution frequencies, only for the dividend connector of a security""") List<FrequencyOption> frequencies) {
}
