package grafioschtrader.dto;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

@Schema(description = """
    Request of the administrator to move the active until date of a security and to fill the trading days after its
    last price up to the new date with one close.""")
public class ActiveToExtensionRequest {

  @Schema(description = "New active until date; not before the current one and not after today")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @NotNull
  public LocalDate activeToDate;

  @Schema(description = "Close of every added price, for a bond usually the redemption price of 100")
  @NotNull
  @DecimalMin(value = "0.0", inclusive = false)
  public Double close;
}
