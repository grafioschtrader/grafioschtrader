package grafioschtrader.gtnet.model;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.gnet.dataset.GNetDataset;
import grafioschtrader.gtnet.GTNetExchangeKindType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Version 1 of the dataset {@code security-action}: the security actions recorded for a list of ISINs, together with
 * those of their successors. A released version never changes, a different content becomes the next version.
 */
public final class SecurityActionDatasetV1 {

  /** Largest number of actions sent for one requested ISIN, its successors included. */
  public static final int MAX_ACTIONS_PER_ISIN = 20;

  /** Largest number of targets of one spin-off. */
  public static final int MAX_ALLOTMENTS = 10;

  public static final GNetDataset<Query, Answer> DATASET = new GNetDataset<>("security-action", 1,
      GTNetExchangeKindType.SECURITY_METADATA, Query.class, Answer.class);

  @Schema(description = "ISINs of public instruments whose actions are wanted")
  public record Query(List<String> isins) {
  }

  @Schema(description = "Recorded actions, each once")
  public record Answer(List<Action> actions) {
  }

  @Schema(description = """
      A recorded action. New units = old units x toFactor / fromFactor in lowest terms. An ISIN change always has
      factors, 1 to 1 when only the identifier changed.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Action(
      @Schema(description = "Name of a SecurityActionType; an unknown one is skipped by the receiver") String type,
      LocalDate actionDate, String isinOld, String currencyOld, String isinNew, String currencyNew, Integer fromFactor,
      Integer toFactor,
      @Schema(description = "Price per new unit at which fractions were settled") Double fractionPrice,
      @Schema(description = "Cash per old unit in the currency of the old instrument") Double cashAmount,
      @Schema(description = "Targets of a spin-off") List<Allotment> allotments) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Allotment(String isinNew, String currencyNew, Integer fromFactor, Integer toFactor,
      Double costAllocation, @Schema(description = """
          Name of the SpinOffTaxTreatmentDe recorded for the target. It is optional, and the receiver ignores an unknown
          one""") String taxTreatmentDe,
      @Schema(description = "Share of the cost basis for German tax when it differs") Double costAllocationDe) {
  }

  private SecurityActionDatasetV1() {
  }
}
