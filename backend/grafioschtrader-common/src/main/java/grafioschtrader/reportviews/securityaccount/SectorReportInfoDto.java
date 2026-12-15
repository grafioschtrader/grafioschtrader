package grafioschtrader.reportviews.securityaccount;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import io.swagger.v3.oas.annotations.media.Schema;

/** Publication and valuation information shared by the sector grouping and allocation. */
@Schema(description = """
    Range of known profile dates and positions affected by each warning. The localized history note explains
    the use of current classifications when the valuation date is in the past.""")
public record SectorReportInfoDto(
    @Schema(description = "Oldest as-of date of the profiles used; null when no used profile carries a date")
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate asOfFrom,
    @Schema(description = "Newest as-of date of the profiles used; null when no used profile carries a date")
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate asOfTo,
    @Schema(description = """
        Positions whose composition has no as-of date or one older than gt.sector.max.age.days before today""")
    AffectedDto undatedOrStale,
    @Schema(description = "Positions of funds whose holdings are published while their replication is unconfirmed")
    AffectedDto unconfirmed,
    @Schema(description = "Positions whose sector decision waits for the confirmation of an administrator")
    AffectedDto needsConfirmation,
    @Schema(description = "Positions whose published distribution is about to be recalculated")
    AffectedDto recomputePending,
    @Schema(description = "Positions without a price or exchange rate on the valuation date, valued at 0")
    PriceMissingDto priceMissing,
    @Schema(description = """
        Translated note that the current classification and composition were used; null when the valuation date
        is today""")
    String historyNote,
    @Schema(description = """
        Product hyperlink of every held security that has one, keyed by the id of the security, so that a row naming
        a held security can open the page of its issuer""")
    Map<Integer, String> productLinks) {

  @Schema(description = "Position count and signed account value in the reporting currency, once per position")
  public record AffectedDto(@Schema(description = "Number of affected positions") int count,
      @Schema(description = "Sum of their unrounded account values in the reporting currency") double amount) {
  }

  @Schema(description = "Positions missing a price or exchange rate on the valuation date")
  public record PriceMissingDto(@Schema(description = "Number of positions without a price") int count,
      @Schema(description = "Names of these securities, sorted") List<String> names) {
  }
}
