package grafioschtrader.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.dto.SecurityActionStep.GermanTax;
import grafioschtrader.types.SecurityActionHintReason;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecurityActionQuestion;
import grafioschtrader.types.SecurityActionResearchOutcome;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** Transfer objects of the work list of missing security actions. */
public final class SecurityActionHintDtos {

  private SecurityActionHintDtos() {
  }

  @Schema(description = "One case of the work list")
  public record HintRow(Integer idSecurityActionHint, Integer idSecuritycurrency, String name, String tickerSymbol,
      String currency, @Schema(description = "ISIN of the instrument when the case was opened") String isinOld,
      @Schema(description = "ISIN a dividend or split provider redirects to; it may skip a step") String isinTarget,
      @Schema(description = "Sources that reported the case") List<HintSource> sources,
      @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND) LocalDateTime firstSeen,
      @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND) LocalDateTime lastSeen, int occurrences,
      SecurityActionHintState state,
      @Schema(description = "Has to be sent back with every request that changes the case") int revision,
      SecurityActionHintReason reason,
      @Schema(description = "True when a source still reports a dismissed case") boolean stillReported,
      @Schema(description = "Latest research while it runs or after it failed, null otherwise") ResearchRun research,
      @Schema(description = "Outcome of the latest finished research, null without one") SecurityActionResearchOutcome researchOutcome,
      @Schema(description = "Latest recording in the background while it runs or after it failed, null otherwise") RecordingRun recording,
      @Schema(description = """
          Date of a recorded spin-off that prevents the next ISIN change, because it is dated later and belongs to the
          successor; null without one""") LocalDate blockingSpinOff, @Schema(description = """
          True when what is recorded contradicts the reports, so that a plan of several persons and no single step leads
          on, see HintResolution""") boolean needsResolution) {
  }

  /** State of the latest recording of a case in the background. */
  public enum RecordingRunState {
    WAITING, RUNNING, FAILED
  }

  @Schema(description = "A recording in the background that has not succeeded")
  public record RecordingRun(RecordingRunState state,
      @Schema(description = "Message key of the reason of a failure") String messageKey) {
  }

  @Schema(description = "A case whose next step can be recorded without its form")
  public record RecordableHint(HintRow hint, @Schema(description = """
      The steps in the order they are recorded: the next one of the case first, then the known ones that follow it
      without a gap""") List<RecordableStep> steps) {
  }

  @Schema(description = "A step that can be recorded without its form, and whom it concerns")
  public record RecordableStep(@Schema(description = "The values that are recorded") Draft draft, String isinOld,
      String currencyOld,
      @Schema(description = "Number of tenants that held the old instrument on the day before") int holders,
      @Schema(description = """
          Number of tenants that have to apply an ISIN change; it also counts those with a purchase on the day itself or
          later transactions. Null for another event""") Integer concerned, @Schema(description = """
          True when the step starts from a successor. The numbers then follow from the holders of its predecessors, who
          can still sell before""") boolean provisional, @Schema(description = """
          Day of the latest price a connector delivered after the action, when the old instrument ends with the
          recording because nobody holds it; null otherwise""") LocalDate deliveredAfter) {
  }

  @Schema(description = "A case the administrator has chosen for recording")
  public record RecordRequest(@NotNull Integer idHint,
      @NotNull @Schema(description = "Revision the choice is based on") Integer revision,
      @NotNull @Schema(description = "Key of the step the administrator has seen") String stepKey,
      @NotNull @Min(1) @Schema(description = "Number of consecutive steps to record, from this step on") Integer steps,
      @Schema(description = "Tax treatment of every target of the chosen spin-offs") List<@Valid TaxChoice> taxes) {

    public RecordRequest {
      taxes = taxes == null ? List.of() : taxes;
    }
  }

  @Schema(description = "The German tax treatment an administrator has chosen for one target of a spin-off")
  public record TaxChoice(@NotNull String stepKey, @NotNull String isinNew, @NotNull String currencyNew,
      SpinOffTaxTreatmentDe taxTreatmentDe,
      @Schema(description = "Share of the cost basis for German tax when it differs") Double costAllocationDe) {
  }

  @Schema(description = "Answer to a request to record several cases in the background")
  public record RecordStart(@Schema(description = "Number of steps that are being recorded") int started,
      @Schema(description = """
          Number of steps that were left out, because their case has changed in the meantime""") int changed) {
  }

  /** State of the latest research of a case; the outcome of a finished one is part of the proposal. */
  public enum ResearchRunState {
    WAITING, RUNNING, FAILED
  }

  @Schema(description = "A research that is not finished")
  public record ResearchRun(ResearchRunState state,
      @Schema(description = "Message key of the reason of a failure") String messageKey) {
  }

  @Schema(description = "What a research with a language model costs and passes on, shown before it is started")
  public record ResearchOffer(@Schema(description = "Whether a research can be started") boolean possible,
      @Schema(description = "Message key of the reason why none can be started") String reasonKey,
      @Schema(description = "Model providers of the home tenant with their model, in the order they are tried") List<String> providers,
      @Schema(description = "Name of the tenant whose keys pay the model calls") String payingTenant,
      @Schema(description = "Largest number of model calls, when every provider before the last one fails") int maxModelCalls,
      @Schema(description = "Largest number of searches, paid with the key of the installation") int maxSearches,
      @Schema(description = "Text keys of the values that go to the search service") List<String> searchFields,
      @Schema(description = "Text keys of the values that go to the model provider in addition") List<String> modelFields) {
  }

  @Schema(description = "Request to research a case")
  public record ResearchRequest(@NotNull @Schema(description = "Revision the request is based on") Integer revision) {
  }

  /** Sources of a case, in the order of the bits of {@code security_action_hint.sources}. */
  public enum HintSource {
    HINT_DIVIDEND, HINT_SPLIT, HINT_GTNET, HINT_DEFECT_RESEARCH, HINT_REVERSE_SPLIT, HINT_NASDAQ
  }

  @Schema(description = "A page of the work list")
  public record HintList(List<HintRow> hints, @Schema(description = "Number of cases that match the filter") long total,
      @Schema(description = "Number of cases an administrator still has to decide, whatever the filter") long unsettled) {
  }

  @Schema(description = "A step of a case and how it relates to what GT has recorded")
  public record StepView(@Schema(description = "Identifies the step in later requests") String key,
      SecurityActionStep step, @Schema(description = "GT has recorded this step with these terms") boolean recorded,
      @Schema(description = "This is the next missing step; variants of it are all marked") boolean next) {
  }

  @Schema(description = """
      The values of the next form. An ISIN change with the ratio 1 to 1 has no factors here, because the form leaves them
      empty for a mere change of the identifier.""")
  public record Draft(String stepKey, SecurityActionType actionType, LocalDate actionDate, String isinNew,
      String currencyNew, Integer fromFactor, Integer toFactor, Double fractionPrice, Double cashAmount,
      List<DraftAllotment> allotments, List<String> origins, List<SecurityActionEvidence> evidence,
      @Schema(description = """
          Date of a stored split of the old instrument that expresses this ISIN change and therefore already converts
          the units""") LocalDate eventSplitDate, Integer eventSplitFromFactor, Integer eventSplitToFactor) {
  }

  @Schema(description = "A target of a spin-off in a form")
  public record DraftAllotment(String isinNew, String currencyNew, Integer fromFactor, Integer toFactor,
      Double costAllocation,
      @Schema(description = "Tax treatment all peers agree on, null when none states one or two differ") SpinOffTaxTreatmentDe taxTreatmentDe,
      Double costAllocationDe) {

    public static DraftAllotment of(SecurityActionStep.Allotment allotment) {
      GermanTax tax = allotment.agreedTax();
      return new DraftAllotment(allotment.isinNew(), allotment.currencyNew(), allotment.fromFactor(),
          allotment.toFactor(), allotment.costAllocation(), tax == null ? null : tax.treatment(),
          tax == null ? null : tax.costAllocation());
    }
  }

  @Schema(description = """
      A split that keeps the ISIN as the next step. It is entered in the split editor of the instrument and is no
      security action.""")
  public record SplitDraft(String stepKey, SecurityActionStepEvent event, LocalDate splitDate, Integer fromFactor,
      Integer toFactor, List<SecurityActionEvidence> evidence) {
  }

  @Schema(description = "A case with its proposal")
  public record HintDetail(HintRow hint, List<StepView> steps,
      @Schema(description = "What prevents the next step from being taken over") Set<SecurityActionQuestion> questions,
      @Schema(description = "Actions GT has recorded for the instrument") List<SecurityActionStep> recorded,
      @Schema(description = "Next form, one draft per variant; empty when only a manual entry is possible") List<Draft> drafts,
      @Schema(description = """
          Splits to enter, one per variant, when the next step is a split with date and ratio and the instrument can
          have splits; empty otherwise""") List<SplitDraft> splitDrafts,
      @Schema(description = "Outcome of the latest finished research, null without one") SecurityActionResearch research,
      @Schema(description = """
          The recorded reverse split that has probably replaced the ISIN; null for a case that has another reason or
          knows a step""") RecordedSplit reverseSplit) {
  }

  /** Kind of a step of a resolution plan, in the order they are done. Every constant is the key of its text. */
  public enum ResolutionStepKind {
    RESOLUTION_CORRECT_SPLIT, RESOLUTION_REVERSE, RESOLUTION_DELETE, RESOLUTION_RECORD, RESOLUTION_PRICE_BASIS,
    RESOLUTION_APPLY
  }

  /** Who does a step of a resolution plan. Every constant is the key of its text. */
  public enum ResolutionActor {
    RESOLUTION_BY_CLIENTS, RESOLUTION_BY_ADMINISTRATOR, RESOLUTION_BY_GT
  }

  @Schema(description = "A step of a resolution plan. It names numbers of tenants, never the tenants themselves")
  public record ResolutionStep(ResolutionStepKind kind, ResolutionActor actor, boolean done,
      @Schema(description = "Number of finished actions of a step that has several, null for a step without") Integer completed,
      @Schema(description = "Number of actions of the step, null for a step without") Integer total,
      @Schema(description = "Number of clients that still have to act, null when it is not up to them") Integer clients,
      @Schema(description = "Number of simulation environments beside the clients, null like them") Integer simulations,
      @Schema(description = """
          Number of applications that cannot be reversed at the moment, for example because of a later booking. Only the
          tenant concerned sees the reason""") Integer obstacles,
      @Schema(description = "The actions that are still open in this step") List<SecurityActionStep> actions) {
  }

  @Schema(description = """
      How a contradiction between recorded and reported actions is resolved. It is calculated from the present state on
      every request""")
  public record HintResolution(HintRow hint, Set<SecurityActionQuestion> questions,
      @Schema(description = "What GT has recorded and a source contradicts") List<SecurityActionStep> recorded,
      @Schema(description = "What the sources state instead") List<SecurityActionStep> reported,
      List<ResolutionStep> steps) {
  }

  @Schema(description = "Decision of an administrator on a case")
  public record HintDecision(@NotNull @Schema(description = "Revision the decision is based on") Integer revision,
      @Schema(description = "Reason to dismiss the case; null reopens a dismissed one") SecurityActionHintReason reason) {
  }
}
