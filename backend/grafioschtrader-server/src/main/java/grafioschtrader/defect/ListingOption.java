package grafioschtrader.defect;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    Another stock exchange for a security together with the connectors that deliver its prices there. Both are taken over
    together or not at all""")
public record ListingOption(@Schema(description = "MIC of the stock exchange") String mic,
    @Schema(description = "Name of the stock exchange") String stockexchangeName, @Schema(description = """
        The most suitable history connector for this exchange, null when the exchange is not recorded
        here""") ConnectorOption history, @Schema(description = """
        The most suitable intraday connector for this exchange, null when none was found; the present one is then
        removed""") ConnectorOption intraday,
    @Schema(description = "Domains of the GTNet instances that carry the security there") List<String> sourceDomains,
    @Schema(description = "What speaks against this exchange, null when nothing does") ListingProblem problem) {

  ListingOption withProblem(ListingProblem newProblem) {
    return new ListingOption(mic, stockexchangeName, history, intraday, sourceDomains, newProblem);
  }

  /** Whether an administrator may choose this exchange. */
  boolean isSelectable() {
    return problem != ListingProblem.LISTING_DEVIATING && problem != ListingProblem.LISTING_UNKNOWN_EXCHANGE;
  }

  /** Whether there is exactly one option and nothing speaks against it. */
  static boolean isRecommended(List<ListingOption> options) {
    return options != null && options.size() == 1 && options.getFirst().problem() == null;
  }
}
