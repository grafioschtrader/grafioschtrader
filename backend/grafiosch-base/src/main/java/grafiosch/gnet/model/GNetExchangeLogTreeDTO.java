package grafiosch.gnet.model;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Tree structure DTO for GTNet exchange log display. Contains separate trees for supplier and consumer statistics.
 */
@Schema(description = "Exchange log tree for a single GTNet, with supplier and consumer subtrees")
public class GNetExchangeLogTreeDTO {

  @Schema(description = "GTNet identifier")
  public Integer idGNet;

  @Schema(description = "Domain name of the remote GTNet")
  public String domainRemoteName;

  @Schema(description = "Root node for supplier (receiver) statistics")
  public GNetExchangeLogNodeDTO supplierTotal;

  @Schema(description = "Root node for consumer (requester) statistics")
  public GNetExchangeLogNodeDTO consumerTotal;

  public GNetExchangeLogTreeDTO() {
  }

  public GNetExchangeLogTreeDTO(Integer idGNet, String domainRemoteName) {
    this.idGNet = idGNet;
    this.domainRemoteName = domainRemoteName;
    this.supplierTotal = new GNetExchangeLogNodeDTO("Supplier Total", null, null);
    this.consumerTotal = new GNetExchangeLogNodeDTO("Consumer Total", null, null);
  }
}
