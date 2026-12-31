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
 * Version 1 of the dataset {@code security-dividend}: the past dividends an instance has obtained itself for public
 * securities. A released version never changes, a different content becomes the next version.
 */
public final class SecurityDividendDatasetV1 {

  public static final GNetDataset<Query, Answer> DATASET = new GNetDataset<>("security-dividend", 1,
      GTNetExchangeKindType.DIVIDEND_DATA, Query.class, Answer.class);

  @Schema(description = "Public securities whose dividends are wanted")
  public record Query(List<Listing> listings) {
  }

  public record Listing(String isin, String currency) {
  }

  @Schema(description = """
      One series per security with dividends to send. An unknown and a private security and one without such dividends are
      all missing""")
  public record Answer(List<Series> series) {
  }

  @Schema(description = "All past dividends the supplier may send for one security, ordered by ex-date")
  public record Series(String isin, String currency, @Schema(description = """
      Never empty. Several payments on one ex-date are possible, for example a regular and a special
      dividend""") List<Payment> payments) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Payment(@JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate exDate,
      @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate payDate,
      @Schema(description = "Amount per share as it was paid") Double amount, @Schema(description = """
          Amount per share, adjusted to the splits the supplier knows""") Double amountAdjusted,
      @Schema(description = """
          Currency of the dividend, ISO 4217. It may differ from the currency of the security""") String currency) {
  }

  private SecurityDividendDatasetV1() {
  }
}
