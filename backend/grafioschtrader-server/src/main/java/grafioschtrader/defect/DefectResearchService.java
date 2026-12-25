package grafioschtrader.defect;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.TaskBackgroundException;
import grafioschtrader.defect.DefectResearchAssignment.Case;
import grafioschtrader.defect.DefectResearchAssignment.Finding;
import grafioschtrader.dto.DefectResearchResult;
import grafioschtrader.dto.DefectResearchResult.Run;
import grafioschtrader.dto.RecordedSplit;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchOffer;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchRun;
import grafioschtrader.dto.SecurityActionResearch;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.entities.SecuritycurrencyDefectResearch;
import grafioschtrader.repository.SecurityActionHintJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectResearchJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectResearchJpaRepository.OutcomeRow;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.research.WebResearchRun;
import grafioschtrader.research.WebResearchService;
import grafioschtrader.securityaction.research.ResearchStepVerifier;
import grafioschtrader.service.SecurityActionChainService;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.AIRequestPurpose;
import grafioschtrader.types.DefectResearchEvent;
import grafioschtrader.types.DefectResearchOutcome;
import grafioschtrader.types.SecurityActionResearchOutcome;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.TaskTypeExtended;
import tools.jackson.databind.ObjectMapper;

/**
 * Researches on request of an administrator why a security has no prices any more. A proved security action goes into
 * the hint of the security, every other event into a result of its own; nothing changes the security itself.
 */
@Service
public class DefectResearchService {

  static final String REFUSED_KEY = "gt.defect.research.refused";
  static final String RUNNING_KEY = "gt.defect.research.running";

  private static final Logger log = LoggerFactory.getLogger(DefectResearchService.class);

  private static final TaskTypeExtended TASK_TYPE = TaskTypeExtended.SECURITY_DEFECT_RESEARCH;
  private static final String ENTITY = Security.class.getSimpleName();

  /** Text keys of the values the model receives besides those of the search. */
  private static final List<String> MODEL_FIELDS = List.of("CURRENCY", "STOCKEXCHANGE", "LAST_SUCCESS_DATE",
      "LOCALE_STR", "DEFECT_RESEARCH_VENUES", "DEFECT_RESEARCH_SPLITS", "DEFECT_RESEARCH_OTHER_LISTING",
      "SECURITY_ACTION_RESEARCH_RECORDED", "SECURITY_ACTION_RESEARCH_PAGES");

  private final SecuritycurrencyDefectService defectService;
  private final SecurityEndService securityEndService;
  private final TradingVenueService tradingVenueService;
  private final SecurityJpaRepository securities;
  private final SecuritysplitJpaRepository splits;
  private final SecurityActionJpaRepository actions;
  private final SecurityActionHintJpaRepository hints;
  private final SecuritycurrencyDefectResearchJpaRepository results;
  private final SecurityActionHintService hintService;
  private final SecurityActionChainService chain;
  private final WebResearchService webResearch;
  private final DefectEventVerifier eventVerifier;
  private final ResearchStepVerifier stepVerifier;
  private final ObjectMapper objectMapper;
  private final TransactionTemplate ownTransaction;

  public DefectResearchService(SecuritycurrencyDefectService defectService, SecurityEndService securityEndService,
      TradingVenueService tradingVenueService, SecurityJpaRepository securities, SecuritysplitJpaRepository splits,
      SecurityActionJpaRepository actions, SecurityActionHintJpaRepository hints,
      SecuritycurrencyDefectResearchJpaRepository results, SecurityActionHintService hintService,
      SecurityActionChainService chain, WebResearchService webResearch, DefectEventVerifier eventVerifier,
      ResearchStepVerifier stepVerifier, ObjectMapper objectMapper, PlatformTransactionManager transactionManager) {
    this.defectService = defectService;
    this.securityEndService = securityEndService;
    this.tradingVenueService = tradingVenueService;
    this.securities = securities;
    this.splits = splits;
    this.actions = actions;
    this.hints = hints;
    this.results = results;
    this.hintService = hintService;
    this.chain = chain;
    this.webResearch = webResearch;
    this.eventVerifier = eventVerifier;
    this.stepVerifier = stepVerifier;
    this.objectMapper = objectMapper;
    ownTransaction = new TransactionTemplate(transactionManager);
    ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  // ---- list

  /**
   * Adds to the instruments of an administrator whether the cause can be researched and what is known of researches.
   * For any other user both fields stay empty.
   *
   * @param user   the caller
   * @param groups the defective instruments
   */
  public void addResearch(User user, List<InstrumentDefectGroup> groups) {
    if (!UserAccessHelper.isAdmin(user) || groups.isEmpty()) {
      return;
    }
    List<Integer> ids = groups.stream().filter(group -> "S".equals(group.dtype) && group.idTenantPrivate == null)
        .map(group -> group.idSecuritycurrency).toList();
    Set<Integer> replaced = ids.isEmpty() ? Set.of() : replaced(ids);
    Set<Integer> hinted = ids.isEmpty() ? Set.of() : hinted(ids);
    Map<Integer, ResearchRun> runs = webResearch.unfinishedRuns(TASK_TYPE, ENTITY, ids);
    Map<Integer, OutcomeRow> outcomes = ids.isEmpty() ? Map.of()
        : results.findOutcomes(ids).stream().collect(Collectors.toMap(OutcomeRow::getIdSecuritycurrency, row -> row));
    for (InstrumentDefectGroup group : groups) {
      Integer id = group.idSecuritycurrency;
      group.setResearchBlock(blockOf(group, replaced.contains(id), hinted.contains(id)));
      ResearchRun run = runs.get(id);
      OutcomeRow row = outcomes.get(id);
      if (run != null || row != null) {
        group.setResearch(
            new DefectResearchState(run == null ? null : run.state(), run == null ? null : run.messageKey(),
                row == null ? null : row.toOutcome(), row == null ? null : row.getFinishedAt()));
      }
    }
  }

  /** The first reason against a research, null when there is none. */
  private static DefectResearchBlock blockOf(InstrumentDefectGroup group, boolean replaced, boolean hinted) {
    if (!"S".equals(group.dtype) || !SecurityActionHintService.isEligible(group.isin, group.idTenantPrivate)) {
      return DefectResearchBlock.NOT_PUBLIC_ISIN;
    }
    if (replaced) {
      return DefectResearchBlock.ACTION_RECORDED;
    }
    if (hinted) {
      return DefectResearchBlock.OPEN_HINT;
    }
    return hasConnectorDefect(group) ? null : DefectResearchBlock.NO_CONNECTOR_DEFECT;
  }

  /** The securities whose cause is recorded as a security action or is being settled in an open hint. */
  private Set<Integer> replacedOrHinted(List<Integer> ids) {
    Set<Integer> settled = new HashSet<>(replaced(ids));
    settled.addAll(hinted(ids));
    return settled;
  }

  /**
   * The securities with an open hint to a security action. One that rests on a reverse split only does not count: the
   * split does not explain why the prices have ended.
   */
  private Set<Integer> hinted(List<Integer> ids) {
    return hints.findByIdSecuritycurrencyIn(ids).stream()
        .filter(hint -> hint.getState().isUnsettled() && !hint.isOnlyReverseSplit())
        .map(SecurityActionHint::getIdSecuritycurrency).collect(Collectors.toSet());
  }

  /** The securities that a recorded ISIN change or merger has ended, a merger paid in cash included. */
  private Set<Integer> replaced(List<Integer> ids) {
    return actions.findBySecurityOld_IdSecuritycurrencyInOrderByActionDateAsc(ids).stream()
        .filter(action -> action.getActionType() != SecurityActionType.SPIN_OFF)
        .map(action -> action.getSecurityOld().getIdSecuritycurrency()).collect(Collectors.toSet());
  }

  private static boolean hasConnectorDefect(InstrumentDefectGroup group) {
    return group.defects.stream()
        .anyMatch(defect -> DefectField.fromColumn(defect.field).filter(DefectField::isConnectorField).isPresent());
  }

  // ---- start

  /**
   * Describes what a research costs and passes on.
   *
   * @param user the administrator, whose home tenant pays the model calls
   * @return the offer, with the reason when no research is possible
   */
  public ResearchOffer offer(User user) {
    return webResearch.offer(user, AIRequestPurpose.RESEARCH_DEFECT_CAUSE, MODEL_FIELDS, WebResearchRun.MAX_SEARCHES);
  }

  /**
   * Enqueues the research of a security. Nothing is enqueued while one is waiting or running.
   *
   * @param idSecuritycurrency the security
   * @param user               the administrator
   * @throws DataViolationException when no research is possible, or not of this instrument
   * @throws SecurityException      when the instrument does not exist or is a private security of another tenant
   */
  public void start(Integer idSecuritycurrency, User user) {
    defectService.loadVisibleInstrument(user, idSecuritycurrency);
    WebResearchService.requirePossible(offer(user));
    ownTransaction.executeWithoutResult(_ -> {
      Security security = securities.findByIdForSecurityAction(idSecuritycurrency).orElse(null);
      if (!isDefective(user, security) || !replacedOrHinted(List.of(idSecuritycurrency)).isEmpty()) {
        throw new DataViolationException("research", REFUSED_KEY, null);
      }
      webResearch.enqueue(TASK_TYPE, ENTITY, idSecuritycurrency, user);
    });
  }

  private boolean isDefective(User user, Security security) {
    return SecurityActionHintService.isEligible(security) && defectService
        .defectFields(user, security.getIdSecuritycurrency()).stream().anyMatch(DefectField::isConnectorField);
  }

  // ---- run

  /** What identifies the security of a run; a change of any of it makes the result worthless. */
  private record Snapshot(String isin, Integer idStockexchange, String currency, String idConnectorHistory,
      String urlHistoryExtend) {

    private static Snapshot of(Security security) {
      return new Snapshot(security.getIsin(), security.getStockexchange().getIdStockexchange(), security.getCurrency(),
          security.getIdConnectorHistory(), security.getUrlHistoryExtend());
    }
  }

  /**
   * Researches the cause of a security's defects and stores the result.
   *
   * @param idSecuritycurrency the security
   * @param idUser             the administrator who has started the research, null for a task created by hand
   * @param available          time until the task times out
   * @throws TaskBackgroundException with the message key of the cause when the research ends without a result
   */
  public void run(Integer idSecuritycurrency, Integer idUser, Duration available) throws TaskBackgroundException {
    long startedNanos = System.nanoTime();
    User user = webResearch.requireAdmin(idUser);
    Case read = ownTransaction.execute(_ -> readCase(idSecuritycurrency, user));
    if (read == null) {
      throw new TaskBackgroundException(DefectResearchAssignment.FAILED_CHANGED, false);
    }
    // Asked outside the transaction, which would otherwise stay open during the requests
    Case researched = read.with(tradingVenueService.lookUp(read.security(), read.today()));
    Snapshot snapshot = Snapshot.of(researched.security());
    Finding finding = webResearch.run(new DefectResearchAssignment(researched, eventVerifier, stepVerifier,
        () -> isUnchanged(user, securities.findById(idSecuritycurrency).orElse(null), snapshot),
        user.createAndGetJavaLocale()), user, available.minusNanos(System.nanoTime() - startedNanos));
    boolean stored = Boolean.TRUE.equals(ownTransaction.execute(_ -> {
      Security security = securities.findByIdForSecurityAction(idSecuritycurrency).orElse(null);
      boolean unchanged = isUnchanged(user, security, snapshot);
      if (unchanged) {
        store(security, finding, researched);
      }
      return unchanged;
    }));
    if (!stored) {
      throw new TaskBackgroundException(DefectResearchAssignment.FAILED_CHANGED, false);
    }
  }

  private Case readCase(Integer idSecuritycurrency, User user) {
    Security security = securities.findById(idSecuritycurrency).orElse(null);
    return !isDefective(user, security) || !replacedOrHinted(List.of(idSecuritycurrency)).isEmpty() ? null
        : new Case(security, securityEndService.lastDeliveredPrice(idSecuritycurrency).orElse(null),
            LocalDate.now(ZoneOffset.UTC), chain.recordedSteps(security), recordedSplits(idSecuritycurrency), List.of(),
            null);
  }

  private List<RecordedSplit> recordedSplits(Integer idSecuritycurrency) {
    return splits.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecuritycurrency).stream()
        .map(split -> new RecordedSplit(split.getSplitDate(), split.getFromFactor(), split.getToFactor())).toList();
  }

  /** A hint that has come up in the meantime is no obstacle, the steps are added to it. */
  private boolean isUnchanged(User user, Security security, Snapshot snapshot) {
    return security != null && Snapshot.of(security).equals(snapshot) && isDefective(user, security)
        && replaced(List.of(security.getIdSecuritycurrency())).isEmpty();
  }

  /** Writes hint and result in the transaction of the caller, so that both or neither are stored. */
  private void store(Security security, Finding finding, Case researched) {
    LocalDateTime finishedAt = SecurityActionHintService.now().withNano(0);
    boolean openHint = !finding.steps().isEmpty() && hintService.takeOverDefectResearch(security, finding.steps(),
        new SecurityActionResearch(SecurityActionResearchOutcome.ACTIONS, finishedAt, finding.model(), finding.urls(),
            finding.droppedSteps(), finding.openPoints()));
    Run run = new Run(finishedAt, outcome(openHint, finding), finding.model(), finding.urls(), finding.events(),
        finding.droppedEvents(), finding.droppedSteps(), finding.openPoints(), finding.explanation(),
        researched.otherListing(), researched.otherListing() == null ? null : researched.replacingSplit().orElse(null));
    SecuritycurrencyDefectResearch row = results.findByIdSecuritycurrency(security.getIdSecuritycurrency())
        .orElseGet(() -> new SecuritycurrencyDefectResearch(security.getIdSecuritycurrency()));
    DefectResearchResult result = DefectResearchResult.add(readResult(row), run);
    row.setResult(security, result.effective().outcome(), result.effective().finishedAt(),
        objectMapper.writeValueAsString(result));
    results.save(row);
  }

  private static DefectResearchOutcome outcome(boolean openHint, Finding finding) {
    if (openHint) {
      return DefectResearchOutcome.ACTIONS;
    }
    if (finding.events().isEmpty()) {
      return DefectResearchOutcome.UNCLEAR;
    }
    return finding.events().stream().allMatch(event -> event.event() == DefectResearchEvent.STILL_TRADED)
        ? DefectResearchOutcome.STILL_TRADED
        : DefectResearchOutcome.EVENTS;
  }

  /**
   * The stored result of a row.
   *
   * @param row the row, a new one has no result
   * @return the result, null when there is none or it cannot be read
   */
  DefectResearchResult readResult(SecuritycurrencyDefectResearch row) {
    if (row.getResultJson() == null) {
      return null;
    }
    try {
      return objectMapper.readValue(row.getResultJson(), DefectResearchResult.class);
    } catch (RuntimeException e) {
      log.warn("The research result of security {} cannot be read: {}", row.getIdSecuritycurrency(), e.getMessage());
      return null;
    }
  }

  // ---- discard

  /**
   * Deletes the result of a security. Steps that went into a hint stay there.
   *
   * @param idSecuritycurrency the security
   * @param user               the administrator
   * @throws ResponseStatusException with status 409 while a research is waiting or running
   */
  public void discard(Integer idSecuritycurrency, User user) {
    defectService.loadVisibleInstrument(user, idSecuritycurrency);
    ownTransaction.executeWithoutResult(_ -> {
      securities.findByIdForSecurityAction(idSecuritycurrency);
      if (webResearch.isPending(TASK_TYPE, ENTITY, idSecuritycurrency)) {
        throw new ResponseStatusException(HttpStatus.CONFLICT, RUNNING_KEY);
      }
      results.deleteResult(idSecuritycurrency);
    });
  }

  /** Whether a stored result was made for another state of the security than the present one. */
  static boolean isObsolete(SecuritycurrencyDefectResearch row, Security security) {
    return !Objects.equals(row.getIsin(), security.getIsin())
        || !Objects.equals(row.getIdStockexchange(), security.getStockexchange().getIdStockexchange());
  }
}
