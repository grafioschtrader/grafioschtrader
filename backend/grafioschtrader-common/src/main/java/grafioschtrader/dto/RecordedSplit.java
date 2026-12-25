package grafioschtrader.dto;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;

import grafiosch.BaseConstants;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "A split that is recorded for a security")
public record RecordedSplit(@JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate date,
    @Schema(description = "Units before the split") int oldUnits,
    @Schema(description = "Units the old ones became") int newUnits) {

  /** Whether fewer units result, which in most countries brings a new ISIN. */
  @JsonIgnore
  public boolean isReverse() {
    return oldUnits > newUnits;
  }
}
