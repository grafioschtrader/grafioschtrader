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
 * Version 1 of the dataset {@code security-state}: how an instance carries public securities at present. A released
 * version never changes, a different content becomes the next version.
 */
public final class SecurityStateDatasetV1 {

  public static final GNetDataset<Query, Answer> DATASET = new GNetDataset<>("security-state", 1,
      GTNetExchangeKindType.SECURITY_METADATA, Query.class, Answer.class);

  /** What a connector is used for; the names travel. */
  public enum FeedUse {
    HISTORY, INTRADAY, DIVIDEND
  }

  @Schema(description = "Public securities whose state is wanted")
  public record Query(List<Listing> listings) {
  }

  public record Listing(String isin, String currency) {
  }

  @Schema(description = "One state per known security. An unknown and a private one are both missing")
  public record Answer(List<State> states) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record State(String isin, String currency, @Schema(description = "MIC of the stock exchange") String mic,
      @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate activeToDate, @Schema(description = """
          Day of the newest price a connector delivered. A filled, calculated or entered price does not
          count""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate lastPriceDate,
      @Schema(description = "Name of a DistributionFrequency") String distributionFrequency,
      @Schema(description = """
          Day from which the issuer delivers no prices any more, only for a security marked so""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate noDataSince,
      @Schema(description = """
          First day without trading, only for a marked security and independent of
          noDataSince""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate noTradingSince,
      @Schema(description = """
          Whether an ISIN change or a merger of the security is recorded; its terms are in the dataset
          security-action""") Boolean replaced,
      @Schema(description = "The connectors in use, at most one per use") List<Feed> feeds) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Feed(@Schema(description = "Name of a FeedUse; an unknown one is skipped by the receiver") String use,
      @Schema(description = "Connector id without its prefix") String family, String urlExtension,
      @Schema(description = "Address of the data source, only for a generic connector") String domainUrl,
      @Schema(description = "Pattern of its URL extensions, only for a generic connector") String regexUrlPattern,
      @Schema(description = """
          Whether the supplier has exhausted its own attempts to load with this
          connector""") Boolean failing) {
  }

  private SecurityStateDatasetV1() {
  }
}
