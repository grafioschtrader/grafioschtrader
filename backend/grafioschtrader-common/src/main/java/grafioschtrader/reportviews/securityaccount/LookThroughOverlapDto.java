package grafioschtrader.reportviews.securityaccount;

import java.util.List;
import java.util.Map;

import grafioschtrader.types.OverlapStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/** Pairwise overlap of the published compositions of the held funds, before the leverage of the held product. */
@Schema(description = """
    Overlap of the held funds with a published composition. The overlap of two funds is the sum over companies of the
    smaller weight, after adding up each fund's weights per company, so different share classes of one grouped company
    overlap. All values are percentage points of the whole fund.""")
public record LookThroughOverlapDto(@Schema(description = "Held funds with identified holdings, by name")
List<OverlapFundDto> funds,
    @Schema(description = "One cell for each unordered pair of funds") List<OverlapCellDto> cells,
    @Schema(description = """
        Held funds with a published profile but without identified holdings, by name. They cannot be compared and
        appear in no cell.""") List<OverlapFundDto> withoutHoldings,
    @Schema(description = "Product hyperlink of every held security that has one, keyed by the id of the security")
    Map<Integer, String> productLinks) {

  /**
   * Returns this overlap with the product hyperlinks of the held securities, which only the report layer knows.
   *
   * @param links product hyperlinks keyed by the id of the security
   * @return a copy carrying the links
   */
  public LookThroughOverlapDto withProductLinks(Map<Integer, String> links) {
    return new LookThroughOverlapDto(funds, cells, withoutHoldings, links);
  }

  @Schema(description = "A held fund of the matrix")
  public record OverlapFundDto(@Schema(description = "Held security") Integer idSecuritycurrency,
      @Schema(description = "Name of the security") String name,
      @Schema(description = "Sum of the weights of the identified issues in percentage points")
      double identifiedPercentage,
      @Schema(description = "Number of identified issues") int holdingCount,
      @Schema(description = "The composition contains a short position") boolean shortPosition) {
  }

  @Schema(description = """
      Overlap of two funds with identified holdings. With a short position in either fund the status is NOT_COMPARABLE
      and the values are null, never zero.""")
  public record OverlapCellDto(@Schema(description = "First fund") Integer idSecuritycurrencyA,
      @Schema(description = "Second fund") Integer idSecuritycurrencyB,
      @Schema(description = "Whether the compositions can be compared") OverlapStatus status,
      @Schema(description = "Overlap at company level") Double companyOverlap,
      @Schema(description = "Overlap at the level of single issues, where share classes stay apart")
      Double issueOverlap,
      @Schema(description = "Smaller identified weight of the two funds, the bound of the overlap") Double bound,
      @Schema(description = "Up to five largest common companies by their smaller weight")
      List<CommonCompanyDto> commonCompanies) {
  }

  @Schema(description = "A company held by both funds")
  public record CommonCompanyDto(@Schema(description = "Company key, null for a single listing") String companyKey,
      @Schema(description = "Issue with the largest combined weight") Integer idEquityIssue,
      @Schema(description = "ISIN of that issue") String isin, @Schema(description = "Name of that issue") String name,
      @Schema(description = "Weight in the first fund in percentage points") double percentageA,
      @Schema(description = "Weight in the second fund in percentage points") double percentageB) {
  }
}
