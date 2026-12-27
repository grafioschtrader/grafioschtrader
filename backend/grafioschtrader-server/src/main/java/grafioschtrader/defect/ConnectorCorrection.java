package grafioschtrader.defect;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(description = "The connectors to be replaced for one security; a connector that is missing here stays as it is")
public record ConnectorCorrection(@NotNull Integer idSecuritycurrency, @Valid NewConnector history,
    @Valid NewConnector intraday, @Valid NewConnector dividend) {

  @Schema(description = "A connector with its URL extension, null when the connector needs none")
  public record NewConnector(@NotBlank @Size(max = 35) String idConnector, @Size(max = 254) String urlExtension) {
  }
}
