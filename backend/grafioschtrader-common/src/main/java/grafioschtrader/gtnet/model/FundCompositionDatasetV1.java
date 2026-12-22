package grafioschtrader.gtnet.model;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.BaseConstants;
import grafiosch.gnet.dataset.GNetDataset;
import grafioschtrader.gtnet.GTNetExchangeKindType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Version 1 of the dataset {@code fund-composition}: the composition of one fund without the sectors of its equities.
 * All weights are fractions of the whole fund. A released version never changes, a different content becomes the next
 * version.
 */
public final class FundCompositionDatasetV1 {

  public static final GNetDataset<Query, Answer> DATASET = new GNetDataset<>("fund-composition", 1,
      GTNetExchangeKindType.SECTOR_DATA, Query.class, Answer.class);

  @Schema(description = "ISIN of one public fund, so that a failure concerns one fund only")
  public record Query(String isin) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Answer(
      @Schema(description = "Absent for a fund that is unknown, private or no longer shared") Composition composition) {
  }

  @Schema(description = "The fields of the offer in fund-inventory, the totals and the rows")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Composition(String isin, String assetClass, String kind, String origin,
      @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate asOfDate,
      @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_ISO) LocalDateTime fetchedTime, Integer rows,
      @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate publishedDate, String sourceVersion,
      @Schema(description = "Sum of the original weights before scaling") Double rawWeightSum,
      @Schema(description = "Sum of the gross weights of all sleeves") Double grossWeight,
      @Schema(description = "Gross weight of the equities that are not in the list of holdings")
      Double unidentifiedGrossWeight, List<SleeveWeight> weights, List<Holding> holdings, List<Bond> bonds) {
  }

  @Schema(description = """
      Weight of one sleeve and sector. The equities of a composition with holdings are one row without a sector,
      because the sectors of the supplier may come from another peer""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record SleeveWeight(@Schema(description = "Name of the SectorSleeve") String sleeve,
      @Schema(description = "Name of the EconomicSector") String sector, Double weight, Double grossWeight) {
  }

  @Schema(description = "One equity, identified either by its ISIN or by a complete listing, never by both")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Holding(String isin, String mic, String symbol, Double weight, Double grossWeight) {
  }

  @Schema(description = "One bond issuer in one debt sleeve")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Bond(String issuerKey, @Schema(description = "Name of the SectorSleeve") String sleeve, Double weight,
      Double grossWeight,
      @Schema(description = "Part in the currency of the issuer's country, present only with knownWeight")
      Double localWeight,
      @Schema(description = "Part whose currency is known") Double knownWeight) {
  }

  private FundCompositionDatasetV1() {
  }
}
