package grafioschtrader.defect;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    A correction for one defect of a public security, offered by other GTNet instances that load the same security.
    Taking it over opens the normal edit dialog with the suggested value; the save keeps all its checks and rights.""")
public class DefectSuggestion {

  @Schema(description = "Column name of the defective field the suggestion repairs, e.g. id_connector_history")
  public final String field;

  @Schema(description = "Domains of the GTNet instances that use this value for the security")
  public final List<String> sourceDomains;

  @Schema(description = "Suggested connector id of this instance for a connector field, otherwise null")
  public final String connectorId;

  @Schema(description = "Suggested URL extension of the connector; null when the connector needs none")
  public final String urlExtension;

  @Schema(description = "Suggested product link for the field product_link, otherwise null")
  public final String productLink;

  public DefectSuggestion(String field, List<String> sourceDomains, String connectorId, String urlExtension,
      String productLink) {
    this.field = field;
    this.sourceDomains = List.copyOf(sourceDomains);
    this.connectorId = connectorId;
    this.urlExtension = urlExtension;
    this.productLink = productLink;
  }
}
