package grafioschtrader.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    Read-only Portfolio Performance analysis. All references to source objects are PP identifiers.
    Amounts use the major currency of the corresponding account.""")
public record PpAnalysisResult(String format, int version, String baseCurrency, List<BookingCount> counts,
    List<Proposal> portfolios, List<InstrumentMatch> securities, List<String> missingPairs,
    List<Count> ignored, List<Shortfall> shortfalls, List<Finding> findings) {

  @Schema(description = "PP booking count after grouping linked entries and corresponding GT operations.")
  public record BookingCount(String type, int count, String operations) {}

  @Schema(description = "One connected component with the default and most frequent account currency.")
  public record Proposal(String name, String currency, String frequentCurrency, List<AccountRow> accounts) {}

  @Schema(description = "A cash or securities account. Only cash accounts have a balance.")
  public record AccountRow(String uuid, String name, boolean depot, String currency, Double balance,
      boolean negative, boolean retired) {}

  @Schema(description = "A PP instrument and visible GT candidates. Only an eligible exact ISIN match is proposed.")
  public record InstrumentMatch(String uuid, String name, String currency, String isin, String ticker, String wkn,
      String targetCurrency, List<Candidate> candidates, SplitFinding split) {}

  @Schema(description = "A visible security. Other currencies and ticker matches are hints.")
  public record Candidate(int idSecuritycurrency, String name, String currency, boolean proposed) {}

  @Schema(description = "Counts of historical bookings by share basis. A tie leaves the proposal open.")
  public record SplitFinding(int original, int adjusted, int undecided, String proposal) {}

  @Schema(description = "Localized category and number of excluded items.")
  public record Count(String label, int count) {}

  @Schema(description = "Additional rows required and available under the current user's effective limit.")
  public record Shortfall(String entity, int required, int available) {}

  @Schema(description = "Localized diagnostic with source context. Errors block a subsequent import.")
  public record Finding(boolean error, String source, String message) {}
}
