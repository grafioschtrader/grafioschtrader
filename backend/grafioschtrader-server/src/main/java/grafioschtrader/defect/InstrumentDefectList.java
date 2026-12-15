package grafioschtrader.defect;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "All defective instruments visible to the caller, ordered by name")
public class InstrumentDefectList {

  @Schema(description = "One entry per defective instrument")
  public final List<InstrumentDefectGroup> groups;

  @Schema(description = "True when other GTNet instances can suggest corrections for the defects of public securities")
  public final boolean gtnetSuggestionsAvailable;

  public InstrumentDefectList(List<InstrumentDefectGroup> groups, boolean gtnetSuggestionsAvailable) {
    this.groups = groups;
    this.gtnetSuggestionsAvailable = gtnetSuggestionsAvailable;
  }
}
