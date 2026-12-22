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
 * Version 1 of the dataset {@code fund-inventory}: tells in one message of which funds a peer has a composition, before
 * any large answer is requested. A released version never changes, a different content becomes the next version.
 */
public final class FundInventoryDatasetV1 {

  public static final GNetDataset<Query, Answer> DATASET = new GNetDataset<>("fund-inventory", 1,
      GTNetExchangeKindType.SECTOR_DATA, Query.class, Answer.class);

  @Schema(description = "ISINs of public funds whose composition is wanted")
  public record Query(List<String> isins) {
  }

  @Schema(description = "One offer per fund whose composition may be shared")
  public record Answer(List<Offer> offers) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Offer(String isin, @Schema(description = "Name of the AssetclassType of the fund") String assetClass,
      @Schema(description = "HOLDINGS, AGGREGATED or MANUAL of CompositionKind") String kind,
      @Schema(description = "Name of the SectorSource the composition comes from") String origin,
      @Schema(description = "Date the source states for the composition")
      @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate asOfDate,
      @Schema(description = "UTC time the peer obtained it, its age when the source states no date")
      @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_ISO) LocalDateTime fetchedTime,
      @Schema(description = "Number of equity and bond rows of the composition as it would be sent") Integer rows) {
  }

  private FundInventoryDatasetV1() {
  }
}
