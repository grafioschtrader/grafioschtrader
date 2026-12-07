package grafioschtrader.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

@Schema(description = """
    Request of the administrator to send the fixed notice about a security traded or held outside its active range to
    the given clients. Every requested client must still have a transaction or an open position outside the range,
    otherwise the whole request is rejected before any message goes out.""")
public class OutsideActiveRangeNoticeRequest {

  @Schema(description = "Clients to notify; each of their users with write access receives one message")
  @NotEmpty
  public List<Integer> idTenants;

  @Schema(description = "Optional note of the administrator, appended to the fixed text below its own heading")
  @Size(max = 1000)
  public String note;
}
