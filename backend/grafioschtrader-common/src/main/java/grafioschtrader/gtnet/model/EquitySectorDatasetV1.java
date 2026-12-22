package grafioschtrader.gtnet.model;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.BaseConstants;
import grafiosch.gnet.dataset.GNetDataset;
import grafioschtrader.gtnet.GTNetExchangeKindType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Version 1 of the dataset {@code equity-sector}: sector, issuer country and name of equity issues. A released version
 * never changes, a different content becomes the next version.
 */
public final class EquitySectorDatasetV1 {

  public static final GNetDataset<Query, Answer> DATASET = new GNetDataset<>("equity-sector", 1,
      GTNetExchangeKindType.SECTOR_DATA, Query.class, Answer.class);

  @Schema(description = "Equities in public use whose classification is wanted")
  public record Query(List<Equity> queries) {
  }

  @Schema(description = "Identifies an equity either by its ISIN or by a complete listing, never by both")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Equity(String isin, @Schema(description = "MIC of the listing") String mic, String symbol) {
  }

  @Schema(description = "One result per equity about which there is anything to say")
  public record Answer(List<Result> results) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Result(@Schema(description = "Index in the list of the query, starting with 0") Integer position,
      @Schema(description = "Name of one of the eleven business sectors of EconomicSector") String sector,
      @Schema(description = "Name of the SectorSource the sector comes from") String origin,
      @Schema(description = "Date the source states for the sector")
      @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate asOfDate,
      String name, @Schema(description = "ISO 3166 alpha-2 code of the issuer's country") String country) {
  }

  private EquitySectorDatasetV1() {
  }
}
