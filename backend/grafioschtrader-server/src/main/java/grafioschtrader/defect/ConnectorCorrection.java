package grafioschtrader.defect;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(description = """
    The correction of one defective security or currency pair: the connectors to be replaced or, for a security, its end.
    What is missing here stays as it is""")
public record ConnectorCorrection(@NotNull Integer idSecuritycurrency, @Valid NewConnector history,
    @Valid NewConnector intraday, @Valid NewConnector dividend,
    @Schema(description = """
        The end offered for the security, only for an administrator. Refused when the security is held or has a
        later price or transaction""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate activeToDate) {

  @Schema(description = "A connector with its URL extension, null when the connector needs none")
  public record NewConnector(@NotBlank @Size(max = 35) String idConnector, @Size(max = 254) String urlExtension) {
  }
}
