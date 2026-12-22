package grafioschtrader.dto;

import grafioschtrader.entities.Securitysplit;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

@Schema(description = """
    Replaces all splits of a security by the wanted list. The list the editor has read goes along, so that a split
    stored in the meantime, for example by the split connector, is not lost.""")
public class SecuritysplitDeleteAndCreateMultiple extends DeleteAndCreateMultiple {

  @Valid
  private Securitysplit[] securitysplits;

  @Schema(description = """
      The stored splits as the editor has read them. The request is answered with 409 when the stored list differs.""")
  @NotNull
  private Securitysplit[] securitysplitsRead;

  public Securitysplit[] getSecuritysplits() {
    return (securitysplits == null) ? new Securitysplit[0] : securitysplits;
  }

  public void setSecuritysplits(final Securitysplit[] securitysplits) {
    this.securitysplits = securitysplits;
  }

  public Securitysplit[] getSecuritysplitsRead() {
    return securitysplitsRead;
  }

  public void setSecuritysplitsRead(final Securitysplit[] securitysplitsRead) {
    this.securitysplitsRead = securitysplitsRead;
  }

}
