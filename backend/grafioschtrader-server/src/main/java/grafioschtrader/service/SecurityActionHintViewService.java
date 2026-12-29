package grafioschtrader.service;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import grafioschtrader.dto.RecordedSplit;
import grafioschtrader.dto.SecurityActionHintDtos.Draft;
import grafioschtrader.dto.SecurityActionHintDtos.DraftAllotment;
import grafioschtrader.dto.SecurityActionHintDtos.HintDetail;
import grafioschtrader.dto.SecurityActionHintDtos.HintList;
import grafioschtrader.dto.SecurityActionHintDtos.HintResolution;
import grafioschtrader.dto.SecurityActionHintDtos.HintRow;
import grafioschtrader.dto.SecurityActionHintDtos.HintSource;
import grafioschtrader.dto.SecurityActionHintDtos.RecordableHint;
import grafioschtrader.dto.SecurityActionHintDtos.RecordingRun;
import grafioschtrader.dto.SecurityActionHintDtos.RecordingRunState;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchRun;
import grafioschtrader.dto.SecurityActionHintDtos.SplitDraft;
import grafioschtrader.dto.SecurityActionHintDtos.StepView;
import grafioschtrader.dto.SecurityActionProposal;
import grafioschtrader.dto.SecurityActionResearch;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.repository.SecurityActionHintJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.securityaction.research.SecurityActionResearchService;
import grafioschtrader.service.SecurityActionChainService.Conflict;
import grafioschtrader.service.SecurityActionChainService.Evaluation;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecurityActionQuestion;
import grafioschtrader.types.SecurityActionType;

/** Describes the cases of missing security actions for the work list of the administrator. */
@Service
@Transactional(readOnly = true)
public class SecurityActionHintViewService {

  private static final int MAX_PAGE_SIZE = 500;

  private static final List<Byte> UNSETTLED = Arrays.stream(SecurityActionHintState.values())
      .filter(SecurityActionHintState::isUnsettled).map(SecurityActionHintState::getValue).toList();

  /** The questions no single step answers, because something recorded has to be taken back first. */
  private static final Set<SecurityActionQuestion> NEED_RESOLUTION = EnumSet.of(SecurityActionQuestion.LATER_SPIN_OFF,
      SecurityActionQuestion.RECORDED_DIFFERENTLY);

  private final SecurityActionHintJpaRepository hints;
  private final SecurityJpaRepository securities;
  private final SecurityActionHintService hintService;
  private final SecurityActionChainService chain;
  private final SecurityActionResearchService researchService;
  private final SecurityActionHintRecordingService recordingService;
  private final RecordableStepService recordableStepService;
  private final SecurityActionResolutionService resolutionService;

  public SecurityActionHintViewService(SecurityActionHintJpaRepository hints, SecurityJpaRepository securities,
      SecurityActionHintService hintService, SecurityActionChainService chain,
      SecurityActionResearchService researchService, SecurityActionHintRecordingService recordingService,
      RecordableStepService recordableStepService, SecurityActionResolutionService resolutionService) {
    this.hints = hints;
    this.securities = securities;
    this.hintService = hintService;
    this.chain = chain;
    this.researchService = researchService;
    this.recordingService = recordingService;
    this.recordableStepService = recordableStepService;
    this.resolutionService = resolutionService;
  }

  /**
   * Reads a page of the cases, the latest reported first.
   *
   * @param states             the wanted states, null or empty for the cases that still need a decision
   * @param idSecuritycurrency only the case of this instrument, null for all
   * @param page               the page, counted from 0
   * @param size               the number of cases per page, at most 500
   * @return the page and the number of cases that still need a decision
   */
  public HintList list(Collection<SecurityActionHintState> states, Integer idSecuritycurrency, int page, int size) {
    List<Byte> wanted = states == null || states.isEmpty() ? UNSETTLED
        : states.stream().map(SecurityActionHintState::getValue).toList();
    Pageable pageable = PageRequest.of(Math.max(0, page), Math.clamp(size, 1, MAX_PAGE_SIZE),
        Sort.by(Sort.Order.desc("lastSeen"), Sort.Order.desc("idSecurityActionHint")));
    Page<SecurityActionHint> found = idSecuritycurrency == null ? hints.findByStateIn(wanted, pageable)
        : hints.findByStateInAndIdSecuritycurrency(wanted, idSecuritycurrency, pageable);
    Map<Integer, Security> byId = securities
        .findAllById(found.map(SecurityActionHint::getIdSecuritycurrency).getContent()).stream()
        .collect(Collectors.toMap(Security::getIdSecuritycurrency, Function.identity()));
    Runs runs = runsOf(found.getContent());
    return new HintList(
        found.map(hint -> toRow(hint, byId.get(hint.getIdSecuritycurrency()), hintService.readProposal(hint), runs))
            .getContent(),
        found.getTotalElements(), hints.countByStateIn(UNSETTLED));
  }

  /** The researches and recordings of cases that wait, run or have failed. */
  private record Runs(Map<Integer, ResearchRun> researches, Map<Integer, RecordingRun> recordings) {
  }

  private Runs runsOf(Collection<SecurityActionHint> cases) {
    List<Integer> unsettled = cases.stream().filter(hint -> hint.getState().isUnsettled())
        .map(SecurityActionHint::getIdSecurityActionHint).toList();
    return new Runs(researchService.unfinishedRuns(unsettled), recordingService.unfinishedRuns(unsettled));
  }

  /**
   * Reads the cases whose next step can be recorded without a form, the latest reported first, each with the known
   * steps that follow.
   *
   * @return the steps that are ready and not being recorded already, with the values that would be recorded
   */
  public List<RecordableHint> recordable() {
    return list(List.of(SecurityActionHintState.READY), null, 0, MAX_PAGE_SIZE).hints().stream()
        .filter(row -> row.recording() == null || row.recording().state() == RecordingRunState.FAILED)
        .flatMap(row -> toRecordable(row).stream()).toList();
  }

  private Optional<RecordableHint> toRecordable(HintRow row) {
    SecurityActionHint hint = hints.findById(row.idSecurityActionHint()).orElseThrow();
    Security security = securities.findById(row.idSecuritycurrency()).orElseThrow();
    List<SecurityActionStep> steps = hintService.recordableSteps(hint, security);
    if (steps.isEmpty()) {
      return Optional.empty();
    }
    List<Draft> drafts = IntStream.range(0, steps.size()).mapToObj(i -> toDraft(i == 0 ? security : null, steps.get(i)))
        .toList();
    return Optional.of(new RecordableHint(row, recordableStepService.describe(security, steps, drafts)));
  }

  /**
   * Describes a case with its steps and the values of the next form.
   *
   * @param idHint the case
   * @return the case as it is evaluated now
   * @throws ResponseStatusException with status 409 when the case no longer exists
   */
  public HintDetail detail(Integer idHint) {
    SecurityActionHint hint = requireHint(idHint);
    Security security = securities.findById(hint.getIdSecuritycurrency()).orElseThrow();
    Evaluation evaluation = hintService.evaluate(hint, security);
    Set<String> nextKeys = evaluation.next().stream().map(SecurityActionStep::key).collect(Collectors.toSet());
    SecurityActionProposal proposal = hintService.readProposal(hint);
    Runs runs = runsOf(List.of(hint));
    List<StepView> steps = proposal.steps().stream()
        .map(step -> new StepView(step.key(), step, chain.isRecorded(security, step), nextKeys.contains(step.key())))
        .toList();
    List<Draft> drafts = evaluation.next().stream().filter(step -> !step.event().isSplit())
        .map(step -> toDraft(security, step)).toList();
    return new HintDetail(toRow(hint, security, proposal, runs), steps, evaluation.questions(),
        chain.recordedSteps(security), drafts, toSplitDrafts(security, evaluation.next()), proposal.research(),
        reverseSplitOf(hint, security, proposal));
  }

  /**
   * Describes how the contradiction of a case is resolved, with the progress of every step. It can be asked for as long
   * as the case exists, so that the steps after the question has gone are shown as well.
   *
   * @param idHint the case
   * @return the plan as it follows from the present state
   * @throws ResponseStatusException with status 409 when the case no longer exists
   */
  public HintResolution resolution(Integer idHint) {
    SecurityActionHint hint = requireHint(idHint);
    Security security = securities.findById(hint.getIdSecuritycurrency()).orElseThrow();
    SecurityActionProposal proposal = hintService.readProposal(hint);
    Conflict conflict = chain.conflictOf(security, proposal);
    return new HintResolution(toRow(hint, security, proposal, runsOf(List.of(hint))),
        hintService.evaluate(hint, security).questions(), conflict.recorded(), conflict.reported(),
        resolutionService.plan(security, proposal, conflict));
  }

  private SecurityActionHint requireHint(Integer idHint) {
    return hints.findById(idHint)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, SecurityActionHintService.CHANGED_KEY));
  }

  /** The split behind a case that knows nothing else, so that the administrator sees its reason. */
  private RecordedSplit reverseSplitOf(SecurityActionHint hint, Security security, SecurityActionProposal proposal) {
    return (hint.getSources() & SecurityActionHint.SOURCE_REVERSE_SPLIT) == 0 || !proposal.steps().isEmpty() ? null
        : chain.latestReverseSplit(security, LocalDate.now(ZoneOffset.UTC)).orElse(null);
  }

  private static List<SplitDraft> toSplitDrafts(Security security, List<SecurityActionStep> next) {
    return !SecurityActionChainService.canHaveSplits(security) ? List.of()
        : next.stream()
            .filter(step -> step.event().isSplit() && step.actionDate() != null && step.fromFactor() != null
                && step.toFactor() != null)
            .map(step -> new SplitDraft(step.key(), step.event(), step.actionDate(), step.fromFactor(), step.toFactor(),
                step.evidence()))
            .toList();
  }

  private HintRow toRow(SecurityActionHint hint, Security security, SecurityActionProposal proposal, Runs runs) {
    SecurityActionResearch research = proposal.research();
    // Only a case that has a next step or looks ready is evaluated: one that was stored as ready may be outdated
    Evaluation evaluation = hint.getState() == SecurityActionHintState.READY
        || hint.getState() == SecurityActionHintState.NEEDS_INPUT ? hintService.evaluate(hint, security) : null;
    RecordingRun recording = runs.recordings().get(hint.getIdSecurityActionHint());
    if (recording == null && evaluation != null) {
      recording = SecurityActionHintRecordingService.stoppedRun(proposal.chosen(), evaluation);
    }
    List<HintSource> sources = IntStream.range(0, HintSource.values().length)
        .filter(bit -> (hint.getSources() & 1 << bit) != 0).mapToObj(bit -> HintSource.values()[bit]).toList();
    boolean stillReported = hint.getState() == SecurityActionHintState.DISMISSED && hint.getDecidedAt() != null
        && hint.getLastSeen().isAfter(hint.getDecidedAt());
    return new HintRow(hint.getIdSecurityActionHint(), hint.getIdSecuritycurrency(), security.getName(),
        security.getTickerSymbol(), security.getCurrency(), hint.getIsinOld(), hint.getIsinTarget(), sources,
        hint.getFirstSeen(), hint.getLastSeen(), hint.getOccurrences(), hint.getState(), hint.getRevision(),
        hint.getReason(), stillReported, runs.researches().get(hint.getIdSecurityActionHint()),
        research == null ? null : research.outcome(), recording,
        evaluation == null ? null : chain.blockingSpinOff(security, evaluation).orElse(null),
        evaluation != null && evaluation.questions().stream().anyMatch(NEED_RESOLUTION::contains));
  }

  /** The instrument is null for a step that starts at a successor, which GT may not have yet. */
  private Draft toDraft(Security security, SecurityActionStep step) {
    boolean onlyIdentifier = step.changesOnlyIdentifier();
    Securitysplit split = security == null ? null : chain.eventSplit(security, step).orElse(null);
    return new Draft(step.key(), SecurityActionType.valueOf(step.event().name()), step.actionDate(), step.isinNew(),
        step.currencyNew(), onlyIdentifier ? null : step.fromFactor(), onlyIdentifier ? null : step.toFactor(),
        step.fractionPrice(), step.cashAmount(), step.allotments().stream().map(DraftAllotment::of).toList(),
        step.origins(), step.evidence(), split == null ? null : split.getSplitDate(),
        split == null ? null : split.getFromFactor(), split == null ? null : split.getToFactor());
  }
}
