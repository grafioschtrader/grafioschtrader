package grafioschtrader.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Outcome of extending the active range of a security")
public class ActiveToExtensionResult {

  @Schema(description = "Number of prices added for trading days without a price")
  public final int addedQuotes;

  public ActiveToExtensionResult(int addedQuotes) {
    this.addedQuotes = addedQuotes;
  }
}
