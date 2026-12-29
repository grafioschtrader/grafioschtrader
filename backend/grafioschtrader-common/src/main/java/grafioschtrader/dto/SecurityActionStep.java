package grafioschtrader.dto;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    One step on the way from an instrument to its successor, as stated by one or several sources. The ratio follows GT:
    new units = old units x toFactor / fromFactor, in lowest terms. An unknown value is absent; 1 to 1 states that only
    the identifier changes.""")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SecurityActionStep(SecurityActionStepEvent event,
    @Schema(description = "Effective trading day or ex-date") LocalDate actionDate, String isinOld, String currencyOld,
    String isinNew, String currencyNew, Integer fromFactor, Integer toFactor,
    @Schema(description = "Price per new unit in the currency of the successor") Double fractionPrice,
    @Schema(description = "Cash per old unit in the currency of the old instrument") Double cashAmount,
    @Schema(description = "Targets of a spin-off") List<Allotment> allotments,
    @Schema(description = "GTNet peers that state these terms") List<String> origins,
    @Schema(description = "Public sources that prove these terms, found by a research") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<SecurityActionEvidence> evidence,
    @Schema(description = "Name of the successor as a public source states it, given as long as its ISIN is unknown") String successorName) {

  /** Largest number of public sources kept per step. */
  public static final int MAX_EVIDENCE = 2;

  /** Relative difference up to which two amounts count as equal. */
  private static final double AMOUNT_TOLERANCE = 1e-6;

  private static final Comparator<Allotment> BY_TARGET = Comparator
      .comparing(Allotment::isinNew, Comparator.nullsLast(Comparator.naturalOrder()))
      .thenComparing(Allotment::currencyNew, Comparator.nullsLast(Comparator.naturalOrder()));

  /** Order of a proposal: by date, then by key, so that it does not depend on who answered first. */
  public static final Comparator<SecurityActionStep> CHRONOLOGICAL = Comparator
      .comparing(SecurityActionStep::actionDate, Comparator.nullsLast(Comparator.naturalOrder()))
      .thenComparing(SecurityActionStep::key).thenComparing(step -> String.valueOf(step.isinNew()))
      .thenComparing(step -> String.join(",", step.origins()));

  @Schema(description = "A target of a spin-off")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Allotment(String isinNew, String currencyNew, Integer fromFactor, Integer toFactor,
      @Schema(description = "Share of the cost basis that passes to the target, between 0 and 1") Double costAllocation,
      @Schema(description = """
          German tax treatments that were stated for the target, at most one per origin. They are an assessment and no
          part of the terms""") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<GermanTax> taxes) {

    public Allotment {
      taxes = taxes == null ? List.of()
          : taxes.stream().sorted(Comparator.comparing(GermanTax::origin, Comparator.nullsFirst(String::compareTo)))
              .toList();
    }

    public Allotment(String isinNew, String currencyNew, Integer fromFactor, Integer toFactor, Double costAllocation) {
      this(isinNew, currencyNew, fromFactor, toFactor, costAllocation, List.of());
    }

    /**
     * The tax treatment all statements agree on. One that is silent about it does not contradict.
     *
     * @return the treatment without an origin and with the share if that one is undisputed as well, null when nobody
     *         states a treatment or two of them differ
     */
    @JsonIgnore
    public GermanTax agreedTax() {
      if (taxes.isEmpty() || taxes.stream().map(GermanTax::treatment).distinct().count() > 1) {
        return null;
      }
      List<Double> shares = taxes.stream().map(GermanTax::costAllocation).filter(Objects::nonNull).distinct().toList();
      return new GermanTax(null, taxes.getFirst().treatment(), shares.size() == 1 ? shares.getFirst() : null);
    }

    private Allotment withTaxes(List<GermanTax> newTaxes) {
      return new Allotment(isinNew, currencyNew, fromFactor, toFactor, costAllocation, newTaxes);
    }

    private Allotment combine(Allotment other) {
      return new Allotment(isinNew, currencyNew, fromFactor, toFactor,
          costAllocation == null ? other.costAllocation : costAllocation,
          Stream
              .concat(taxes.stream(),
                  other.taxes.stream()
                      .filter(tax -> taxes.stream().noneMatch(own -> Objects.equals(own.origin(), tax.origin()))))
              .toList());
    }
  }

  @Schema(description = "The German tax treatment of a target as one origin states it")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record GermanTax(@Schema(description = "GTNet peer, absent for a statement of this instance") String origin,
      SpinOffTaxTreatmentDe treatment,
      @Schema(description = "Share of the cost basis for German tax, absent when it equals the general one") Double costAllocation) {
  }

  public SecurityActionStep {
    if (fromFactor != null && toFactor != null && fromFactor > 0 && toFactor > 0) {
      int divisor = gcd(fromFactor, toFactor);
      fromFactor = fromFactor / divisor;
      toFactor = toFactor / divisor;
    }
    allotments = allotments == null ? List.of() : allotments.stream().sorted(BY_TARGET).toList();
    origins = origins == null ? List.of() : origins;
    evidence = evidence == null ? List.of() : evidence;
    successorName = isinNew == null ? successorName : null;
  }

  /** A step no public source proves, as a peer or GT itself states it. */
  public SecurityActionStep(SecurityActionStepEvent event, LocalDate actionDate, String isinOld, String currencyOld,
      String isinNew, String currencyNew, Integer fromFactor, Integer toFactor, Double fractionPrice, Double cashAmount,
      List<Allotment> allotments, List<String> origins) {
    this(event, actionDate, isinOld, currencyOld, isinNew, currencyNew, fromFactor, toFactor, fractionPrice, cashAmount,
        allotments, origins, List.of(), null);
  }

  private static int gcd(int a, int b) {
    return b == 0 ? a : gcd(b, a % b);
  }

  /** @return the identity of the step; two steps with the same key and other terms are variants */
  @JsonIgnore
  public String key() {
    return event + "|" + isinOld + "|" + currencyOld + "|" + actionDate;
  }

  /** @return true for an ISIN change that keeps the number of units, which is recorded without a ratio */
  public boolean changesOnlyIdentifier() {
    return event == SecurityActionStepEvent.ISIN_CHANGE && fromFactor != null && fromFactor.equals(toFactor);
  }

  /** @return true when the instrument ends with this step and another one continues it */
  @JsonIgnore
  public boolean leadsToSuccessor() {
    return isinNew != null && (event == SecurityActionStepEvent.ISIN_CHANGE || event == SecurityActionStepEvent.MERGER);
  }

  /** @return true when the instrument ends with this step, whether another one continues it or not */
  @JsonIgnore
  public boolean endsInstrument() {
    return event == SecurityActionStepEvent.ISIN_CHANGE || event == SecurityActionStepEvent.MERGER;
  }

  /** @return the ISINs the holder receives with this step, of a successor and of the targets of a spin-off */
  @JsonIgnore
  public Set<String> targets() {
    return Stream.concat(Stream.ofNullable(isinNew), allotments.stream().map(Allotment::isinNew))
        .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
  }

  public boolean startsAt(String isin, String currency) {
    return Objects.equals(isinOld, isin) && Objects.equals(currencyOld, currency);
  }

  /**
   * Whether two statements of the same step agree. A fraction price or cost allocation that only one of them states is
   * no contradiction.
   *
   * @param other a step with the same key
   * @return true when both describe the same terms
   */
  public boolean sameTerms(SecurityActionStep other) {
    return Objects.equals(isinNew, other.isinNew) && Objects.equals(currencyNew, other.currencyNew)
        && sameRatio(fromFactor, toFactor, other.fromFactor, other.toFactor)
        && (cashAmount == null) == (other.cashAmount == null) && compatible(cashAmount, other.cashAmount)
        && compatible(fractionPrice, other.fractionPrice) && sameAllotments(other.allotments);
  }

  /**
   * Whether another statement of the same merger names the ISIN of the successor of which this one knows only the name.
   *
   * @param other a step with the same key
   * @return true when the other step replaces this one
   */
  public boolean isCompletedBy(SecurityActionStep other) {
    return successorName != null && other.isinNew != null
        && (fromFactor == null || sameRatio(fromFactor, toFactor, other.fromFactor, other.toFactor))
        && (cashAmount == null || other.cashAmount != null && compatible(cashAmount, other.cashAmount));
  }

  private boolean sameAllotments(List<Allotment> others) {
    if (allotments.size() != others.size()) {
      return false;
    }
    for (int i = 0; i < allotments.size(); i++) {
      Allotment a = allotments.get(i);
      Allotment b = others.get(i);
      if (BY_TARGET.compare(a, b) != 0 || !sameRatio(a.fromFactor, a.toFactor, b.fromFactor, b.toFactor)
          || !compatible(a.costAllocation, b.costAllocation)) {
        return false;
      }
    }
    return true;
  }

  private static boolean sameRatio(Integer from1, Integer to1, Integer from2, Integer to2) {
    if (from1 == null || to1 == null || from2 == null || to2 == null) {
      return (from1 == null || to1 == null) && (from2 == null || to2 == null);
    }
    return (long) from1 * to2 == (long) to1 * from2;
  }

  /** Whether two amounts are the same up to rounding. One that is not stated does not contradict. */
  public static boolean compatible(Double a, Double b) {
    return a == null || b == null || Math.abs(a - b) <= AMOUNT_TOLERANCE * Math.max(Math.abs(a), Math.abs(b));
  }

  /**
   * Combines two statements of the same terms: the origins and sources of both, and optional values from the one that
   * has them.
   */
  public SecurityActionStep combine(SecurityActionStep other) {
    return new SecurityActionStep(event, actionDate, isinOld, currencyOld, isinNew, currencyNew, fromFactor, toFactor,
        fractionPrice == null ? other.fractionPrice : fractionPrice, cashAmount, combineAllotments(other.allotments),
        List.copyOf(new TreeSet<>(Stream.concat(origins.stream(), other.origins.stream()).toList())),
        combineEvidence(other.evidence), successorName == null ? other.successorName : successorName);
  }

  /** Two statements with the same terms name the same targets in the same order. */
  private List<Allotment> combineAllotments(List<Allotment> others) {
    return allotments.size() != others.size() ? allotments
        : IntStream.range(0, allotments.size()).mapToObj(i -> allotments.get(i).combine(others.get(i))).toList();
  }

  private List<SecurityActionEvidence> combineEvidence(List<SecurityActionEvidence> others) {
    return Stream
        .concat(evidence.stream(),
            others.stream().filter(other -> evidence.stream().noneMatch(own -> own.url().equals(other.url()))))
        .limit(MAX_EVIDENCE).toList();
  }

  /**
   * The step with other origins. A tax treatment without an origin becomes the one of a single new origin, and that of
   * an origin that no longer states the step leaves with it.
   */
  public SecurityActionStep withOrigins(List<String> newOrigins) {
    String single = newOrigins.size() == 1 ? newOrigins.getFirst() : null;
    List<Allotment> stated = allotments.stream()
        .map(allotment -> allotment.withTaxes(allotment.taxes().stream()
            .map(tax -> tax.origin() == null ? new GermanTax(single, tax.treatment(), tax.costAllocation()) : tax)
            .filter(tax -> tax.origin() != null && newOrigins.contains(tax.origin())).toList()))
        .toList();
    return new SecurityActionStep(event, actionDate, isinOld, currencyOld, isinNew, currencyNew, fromFactor, toFactor,
        fractionPrice, cashAmount, stated, newOrigins, evidence, successorName);
  }

  /** @return only what is recorded of the step, so that two of them are equal when every term is */
  public SecurityActionStep termsOnly() {
    return new SecurityActionStep(event, actionDate, isinOld, currencyOld, isinNew, currencyNew, fromFactor, toFactor,
        fractionPrice, cashAmount, allotments.stream().map(allotment -> allotment.withTaxes(List.of())).toList(),
        List.of());
  }

  public SecurityActionStep withEvidence(List<SecurityActionEvidence> newEvidence) {
    return new SecurityActionStep(event, actionDate, isinOld, currencyOld, isinNew, currencyNew, fromFactor, toFactor,
        fractionPrice, cashAmount, allotments, origins, newEvidence, successorName);
  }

  public SecurityActionStep withSuccessorName(String newSuccessorName) {
    return new SecurityActionStep(event, actionDate, isinOld, currencyOld, isinNew, currencyNew, fromFactor, toFactor,
        fractionPrice, cashAmount, allotments, origins, evidence, newSuccessorName);
  }

  /** @return true while a peer or a public source states the step; without one it leaves the proposal */
  @JsonIgnore
  public boolean isStated() {
    return !origins.isEmpty() || !evidence.isEmpty();
  }
}
