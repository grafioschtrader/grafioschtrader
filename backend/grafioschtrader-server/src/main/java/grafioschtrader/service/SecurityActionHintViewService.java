package grafioschtrader.service;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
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
import grafioschtrader.dto.SecurityActionHintDtos.HintDetail;
import grafioschtrader.dto.SecurityActionHintDtos.HintList;
import grafioschtrader.dto.SecurityActionHintDtos.HintRow;
import grafioschtrader.dto.SecurityActionHintDtos.HintSource;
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
import grafioschtrader.service.SecurityActionChainService.Evaluation;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SecurityActionType;

/** Describes the cases of missing security actions for the work list of the administrator. */
@Service
@Transactional(readOnly = true)
public class SecurityActionHintViewService {

  private static final int MAX_PAGE_SIZE = 500;

  private static final List<Byte> UNSETTLED = Arrays.stream(SecurityActionHintState.values())
      .filter(SecurityActionHintState::isUnsettled).map(SecurityActionHintState::getValue).toList();

  private final SecurityActionHintJpaRepository hints;
  private final SecurityJpaRepository securities;
  private final SecurityActionHintService hintService;
  private final SecurityActionChainService chain;
  private final SecurityActionResearchService researchService;

  public SecurityActionHintViewService(SecurityActionHintJpaRepository hints, SecurityJpaRepository securities,
      SecurityActionHintService hintService, SecurityActionChainService chain,
      SecurityActionResearchService researchService) {
    this.hints = hints;
    this.securities = securities;
    this.hintService = hintService;
    this.chain = chain;
    this.researchService = researchService;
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
    Map<Integer, ResearchRun> runs = researchService.unfinishedRuns(found.getContent().stream()
        .filter(hint -> hint.getState().isUnsettled()).map(SecurityActionHint::getIdSecurityActionHint).toList());
    return new HintList(found.map(
        hint -> toRow(hint, byId.get(hint.getIdSecuritycurrency()), hintService.readProposal(hint).research(), runs))
        .getContent(), found.getTotalElements(), hints.countByStateIn(UNSETTLED));
  }

  /**
   * Describes a case with its steps and the values of the next form.
   *
   * @param idHint the case
   * @return the case as it is evaluated now
   * @throws ResponseStatusException with status 409 when the case no longer exists
   */
  public HintDetail detail(Integer idHint) {
    SecurityActionHint hint = hints.findById(idHint)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, SecurityActionHintService.CHANGED_KEY));
    Security security = securities.findById(hint.getIdSecuritycurrency()).orElseThrow();
    Evaluation evaluation = hintService.evaluate(hint, security);
    Set<String> nextKeys = evaluation.next().stream().map(SecurityActionStep::key).collect(Collectors.toSet());
    SecurityActionProposal proposal = hintService.readProposal(hint);
    Map<Integer, ResearchRun> runs = researchService
        .unfinishedRuns(hint.getState().isUnsettled() ? List.of(idHint) : List.of());
    List<StepView> steps = proposal.steps().stream()
        .map(step -> new StepView(step.key(), step, chain.isRecorded(security, step), nextKeys.contains(step.key())))
        .toList();
    List<Draft> drafts = evaluation.next().stream().filter(step -> !step.event().isSplit())
        .map(step -> toDraft(security, step)).toList();
    return new HintDetail(toRow(hint, security, proposal.research(), runs), steps, evaluation.questions(),
        chain.recordedSteps(security), drafts, toSplitDrafts(security, evaluation.next()), proposal.research(),
        reverseSplitOf(hint, security, proposal));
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

  private static HintRow toRow(SecurityActionHint hint, Security security, SecurityActionResearch research,
      Map<Integer, ResearchRun> runs) {
    List<HintSource> sources = IntStream.range(0, HintSource.values().length)
        .filter(bit -> (hint.getSources() & 1 << bit) != 0).mapToObj(bit -> HintSource.values()[bit]).toList();
    boolean stillReported = hint.getState() == SecurityActionHintState.DISMISSED && hint.getDecidedAt() != null
        && hint.getLastSeen().isAfter(hint.getDecidedAt());
    return new HintRow(hint.getIdSecurityActionHint(), hint.getIdSecuritycurrency(), security.getName(),
        security.getTickerSymbol(), security.getCurrency(), hint.getIsinOld(), hint.getIsinTarget(), sources,
        hint.getFirstSeen(), hint.getLastSeen(), hint.getOccurrences(), hint.getState(), hint.getRevision(),
        hint.getReason(), stillReported, runs.get(hint.getIdSecurityActionHint()),
        research == null ? null : research.outcome());
  }

  private Draft toDraft(Security security, SecurityActionStep step) {
    boolean onlyIdentifier = step.event() == SecurityActionStepEvent.ISIN_CHANGE && step.fromFactor() != null
        && step.fromFactor().equals(step.toFactor());
    Securitysplit split = chain.eventSplit(security, step).orElse(null);
    return new Draft(step.key(), SecurityActionType.valueOf(step.event().name()), step.actionDate(), step.isinNew(),
        step.currencyNew(), onlyIdentifier ? null : step.fromFactor(), onlyIdentifier ? null : step.toFactor(),
        step.fractionPrice(), step.cashAmount(), step.allotments(), step.origins(), step.evidence(),
        split == null ? null : split.getSplitDate(), split == null ? null : split.getFromFactor(),
        split == null ? null : split.getToFactor());
  }
}
