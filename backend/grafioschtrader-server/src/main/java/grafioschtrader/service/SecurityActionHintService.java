package grafioschtrader.service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import grafioschtrader.connector.instrument.IsinRedirectException;
import grafioschtrader.dto.SecurityActionProposal;
import grafioschtrader.dto.SecurityActionProposal.Choice;
import grafioschtrader.dto.SecurityActionResearch;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.repository.SecurityActionHintJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.service.SecurityActionChainService.Evaluation;
import grafioschtrader.types.SecurityActionHintReason;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecurityActionResearchOutcome;
import grafioschtrader.validation.ISINValidator;
import tools.jackson.databind.ObjectMapper;

/**
 * Keeps the cases of missing security actions. A case belongs to the instrument the missing action starts from; when
 * the action is recorded, what is left moves to the case of the successor. Every path locks the instrument first and
 * its case second.
 */
@Service
public class SecurityActionHintService {

  /** Message key of a request that is based on an older state of the case. */
  static final String CHANGED_KEY = "gt.security.action.hint.changed";

  /** Largest size of a stored proposal in bytes. */
  static final int MAX_RESULT_BYTES = 64 * 1024;

  private static final Logger log = LoggerFactory.getLogger(SecurityActionHintService.class);

  /** A concurrent insert or change makes one of two transactions fail; the next attempt sees its result. */
  private static final int ATTEMPTS = 3;

  private final SecurityActionHintJpaRepository hints;
  private final SecurityActionJpaRepository actions;
  private final SecurityJpaRepository securities;
  private final SecurityActionChainService chain;
  private final ObjectMapper objectMapper;
  private final TransactionTemplate ownTransaction;

  public SecurityActionHintService(SecurityActionHintJpaRepository hints, SecurityActionJpaRepository actions,
      SecurityJpaRepository securities, SecurityActionChainService chain, ObjectMapper objectMapper,
      PlatformTransactionManager transactionManager) {
    this.hints = hints;
    this.actions = actions;
    this.securities = securities;
    this.chain = chain;
    this.objectMapper = objectMapper;
    ownTransaction = new TransactionTemplate(transactionManager);
    ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * A step an administrator takes over, or a case that is completed by hand.
   *
   * @param idHint   the case
   * @param revision the revision the form was opened with
   * @param stepKey  key of the step, null for an entry by hand
   */
  public record CaseReference(Integer idHint, Integer revision, String stepKey) {
  }

  /** The steps one peer has stated, and the ISINs for which this answer replaces what it stated before. */
  public record PeerAnswer(String domain, Set<String> answeredIsins, List<SecurityActionStep> steps) {
  }

  /** @return the current time as the cases store it */
  public static LocalDateTime now() {
    return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
  }

  /** Whether an instrument may have a case and be named to a peer. */
  public static boolean isEligible(Security security) {
    return security != null && isEligible(security.getIsin(), security.getIdTenantPrivate());
  }

  /** Like {@link #isEligible(Security)} for a security of which only ISIN and private tenant are known. */
  public static boolean isEligible(String isin, Integer idTenantPrivate) {
    return idTenantPrivate == null && isin != null && !isin.isBlank() && new ISINValidator().isValid(isin, null);
  }

  // ---- redirects

  /**
   * Records that a load was redirected to another ISIN. Never throws, because the load reports the redirect as its own
   * error in any case. A load that runs in a transaction holds locks on instruments it has saved before; the report
   * then waits for its end, since it needs the same rows.
   *
   * @param security  the instrument whose load failed
   * @param redirect  the redirect
   * @param source    bit of the load in {@link SecurityActionHint#getSources()}
   * @param startedAt when the request was sent, see {@link #now()}; it orders the reports of concurrent loads
   */
  public void reportRedirect(Security security, IsinRedirectException redirect, byte source, LocalDateTime startedAt) {
    Integer idSecuritycurrency = security.getIdSecuritycurrency();
    Runnable report = () -> {
      try {
        inOwnTransaction(() -> saveRedirect(idSecuritycurrency, redirect, source, startedAt));
      } catch (RuntimeException e) {
        log.error("The redirect of instrument {} to {} could not be recorded", idSecuritycurrency,
            redirect.getIsinTarget(), e);
      }
    };
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCompletion(int status) {
          report.run();
        }
      });
    } else {
      report.run();
    }
  }

  private void inOwnTransaction(Runnable work) {
    for (int attempt = 1;; attempt++) {
      try {
        ownTransaction.executeWithoutResult(_ -> work.run());
        return;
      } catch (DataAccessException e) {
        if (attempt == ATTEMPTS) {
          throw e;
        }
        log.debug("Attempt {} to change a case failed: {}", attempt, e.getMessage());
      }
    }
  }

  private void saveRedirect(Integer idSecuritycurrency, IsinRedirectException redirect, byte source,
      LocalDateTime startedAt) {
    Security reporting = securities.findById(idSecuritycurrency).orElse(null);
    if (!isEligible(reporting) || !reporting.getIsin().equals(redirect.getIsinOld())) {
      return;
    }
    List<SecurityAction> path = chain.successorActions(reporting);
    Optional<SecurityAction> reached = path.stream()
        .filter(action -> redirect.getIsinTarget().equals(action.getIsinNew())).findFirst();
    if (reached.isPresent()) {
      hints.findForUpdate(reached.get().getSecurityOld().getIdSecuritycurrency())
          .ifPresent(hint -> hint.seen(source, now()));
      return;
    }
    Security last = securities
        .findByIdForSecurityAction(
            path.isEmpty() ? idSecuritycurrency : path.getLast().getSecurityNew().getIdSecuritycurrency())
        .orElseThrow();
    if (isEligible(last)) {
      acceptRedirect(last, redirect.getIsinTarget(), source, startedAt);
    }
  }

  private void acceptRedirect(Security security, String isinTarget, byte source, LocalDateTime startedAt) {
    SecurityActionHint hint = openCase(security);
    hint.seen(source, now());
    boolean changed = false;
    if (hint.getRequestStartedAt() == null || startedAt.isAfter(hint.getRequestStartedAt())) {
      hint.setRequestStartedAt(startedAt);
      changed = setTarget(hint, isinTarget);
    }
    if (changed || hint.getIdSecurityActionHint() == null) {
      evaluate(hint, security, readProposal(hint), changed, 0);
    }
  }

  /** The case of a locked instrument, new when it has none and reset when it was opened for another ISIN. */
  private SecurityActionHint openCase(Security security) {
    SecurityActionHint hint = hints.findForUpdate(security.getIdSecuritycurrency())
        .orElseGet(() -> new SecurityActionHint(security, now()));
    if (!hint.getIsinOld().equals(security.getIsin())) {
      hint.reset(security.getIsin(), now());
      hint.raiseRevision();
    }
    return hint;
  }

  /** Sets another target, which also reopens a dismissed case. */
  private static boolean setTarget(SecurityActionHint hint, String isinTarget) {
    if (Objects.equals(isinTarget, hint.getIsinTarget())) {
      return false;
    }
    hint.setIsinTarget(isinTarget);
    withdrawDecision(hint);
    return true;
  }

  private static void withdrawDecision(SecurityActionHint hint) {
    if (hint.getState() == SecurityActionHintState.DISMISSED) {
      hint.setState(SecurityActionHintState.OPEN);
      hint.setDecision(null, null);
    }
  }

  /**
   * Records that a reverse split has probably replaced the ISIN of an instrument. This is a suspicion only, so the case
   * stays open until a source or an administrator names the step. A new split reopens a dismissed case.
   *
   * @param idSecuritycurrency the instrument
   * @param isin               its ISIN when it was checked
   * @param isinTarget         ISIN under which a data provider lists it, null when none names one
   * @param startedAt          when the data provider was asked, see {@link #now()}
   */
  public void reportReverseSplit(Integer idSecuritycurrency, String isin, String isinTarget, LocalDateTime startedAt) {
    inOwnTransaction(() -> {
      Security security = securities.findByIdForSecurityAction(idSecuritycurrency).orElse(null);
      if (!isEligible(security) || !security.getIsin().equals(isin) || !chain.successorActions(security).isEmpty()) {
        return;
      }
      SecurityActionHint hint = openCase(security);
      SecurityActionProposal proposal = readProposal(hint);
      boolean changed = hint.getState() == SecurityActionHintState.DISMISSED;
      if (changed) {
        withdrawDecision(hint);
        proposal = proposal.withDismissedKeys(Set.of());
      }
      hint.seen(SecurityActionHint.SOURCE_REVERSE_SPLIT, now());
      if (isinTarget != null) {
        hint.setRequestStartedAt(startedAt);
        changed |= setTarget(hint, isinTarget);
      }
      evaluate(hint, security, proposal, changed, 0);
    });
  }

  /**
   * Records what Nasdaq has announced about an instrument. The same notices are read on several days, so nothing
   * changes when the case knows them already.
   *
   * @param idSecuritycurrency the instrument
   * @param isin               its ISIN when the notices were read
   * @param presentIsin        the ISIN after the latest notice; another target that was reported stays, unless one of
   *                           the steps replaces it
   * @param steps              the proved steps, empty when a step before the first notice is missing
   */
  public void reportNotice(Integer idSecuritycurrency, String isin, String presentIsin,
      List<SecurityActionStep> steps) {
    inOwnTransaction(() -> {
      Security security = securities.findByIdForSecurityAction(idSecuritycurrency).orElse(null);
      if (!isEligible(security) || !security.getIsin().equals(isin) || !chain.successorActions(security).isEmpty()) {
        return;
      }
      SecurityActionHint hint = openCase(security);
      SecurityActionProposal known = readProposal(hint);
      SecurityActionProposal combined = known.withSteps(SecurityActionProposal.combine(known.steps(), steps));
      String target = hint.getIsinTarget();
      boolean replaced = target == null || steps.stream().anyMatch(step -> target.equals(step.isinOld()));
      boolean changed = replaced && setTarget(hint, presentIsin);
      changed |= !combined.steps().equals(known.steps());
      if (changed) {
        hint.seen(SecurityActionHint.SOURCE_NASDAQ, now());
        evaluate(hint, security, combined, true, 0);
      }
    });
  }

  // ---- evaluation

  /**
   * Evaluates the cases of instruments and their predecessors again. Belongs into the transaction of every change that
   * can affect them: of a security action, of the splits, of the ISIN and of the visibility of an instrument.
   *
   * @param idSecuritycurrencies the changed instruments, null elements are ignored
   */
  @Transactional
  public void refresh(Collection<Integer> idSecuritycurrencies) {
    Set<Integer> affected = new LinkedHashSet<>();
    idSecuritycurrencies.stream().filter(Objects::nonNull).forEach(id -> addWithPredecessors(id, affected, 0));
    for (Integer id : affected) {
      if (hints.existsByIdSecuritycurrency(id)) {
        Security security = securities.findByIdForSecurityAction(id).orElseThrow();
        SecurityActionHint hint = hints.findForUpdate(id).orElseThrow();
        if (security.getIdTenantPrivate() != null) {
          hints.delete(hint);
        } else {
          evaluate(hint, security, readProposal(hint), false, 0);
        }
      }
    }
  }

  /** Predecessors first, so that what a case hands over is there when the case of the successor is evaluated. */
  private void addWithPredecessors(Integer idSecuritycurrency, Set<Integer> affected, int depth) {
    if (depth < SecurityActionChainService.MAX_CHAIN_LENGTH && !affected.contains(idSecuritycurrency)) {
      actions.findBySecurityNew_IdSecuritycurrency(idSecuritycurrency)
          .forEach(action -> addWithPredecessors(action.getSecurityOld().getIdSecuritycurrency(), affected, depth + 1));
      affected.add(idSecuritycurrency);
    }
  }

  /**
   * Stores the state that follows from the proposal and what GT has recorded, and hands the rest to the successor.
   *
   * @param hint     the locked or new case
   * @param security its instrument
   * @param proposal its proposal
   * @param changed  whether target, decision or proposal have already changed, which raises the revision as well
   * @param depth    number of cases that have handed over before, to end in a cycle of recorded actions
   */
  private void evaluate(SecurityActionHint hint, Security security, SecurityActionProposal proposal, boolean changed,
      int depth) {
    Evaluation evaluation = chain.evaluate(hint, security, proposal, LocalDate.now(ZoneOffset.UTC));
    SecurityActionProposal result = proposal.withQuestions(evaluation.questions());
    if (hint.getState() == SecurityActionHintState.DISMISSED
        && evaluation.state() != SecurityActionHintState.DISMISSED) {
      hint.setDecision(null, null);
    }
    // What an administrator has decided against counts only as long as the case is dismissed or the action recorded
    boolean outdatedDecision = evaluation.successor() == null && evaluation.state() != SecurityActionHintState.DISMISSED
        && !proposal.dismissedKeys().isEmpty();
    if (outdatedDecision) {
      result = result.withDismissedKeys(Set.of());
    }
    if (changed || hint.getState() != evaluation.state() || !proposal.questions().equals(evaluation.questions())) {
      hint.setState(evaluation.state());
      hint.raiseRevision();
      writeProposal(hint, result);
    } else if (outdatedDecision) {
      writeProposal(hint, result);
    }
    hints.save(hint);
    if (evaluation.successor() != null && depth < SecurityActionChainService.MAX_CHAIN_LENGTH) {
      handOver(hint, proposal, evaluation.successor(), depth + 1);
    }
  }

  /** Moves what is left of a settled case to the instrument that replaced the one of the case. */
  private void handOver(SecurityActionHint hint, SecurityActionProposal proposal, SecurityAction action, int depth) {
    Security successor = action.getSecurityNew();
    String target = successor.getIsin().equals(hint.getIsinTarget()) ? null : hint.getIsinTarget();
    List<SecurityActionStep> remaining = SecurityActionProposal.reachableFrom(proposal.steps(), successor.getIsin(),
        successor.getCurrency(), action.getActionDate());
    if (!isEligible(successor) || target == null && remaining.isEmpty()) {
      return;
    }
    securities.findByIdForSecurityAction(successor.getIdSecuritycurrency());
    SecurityActionHint next = openCase(successor);
    boolean changed = false;
    if (target != null && (next.getRequestStartedAt() == null
        || hint.getRequestStartedAt() != null && hint.getRequestStartedAt().isAfter(next.getRequestStartedAt()))) {
      next.setRequestStartedAt(hint.getRequestStartedAt());
      changed = setTarget(next, target);
    }
    SecurityActionProposal known = readProposal(next);
    SecurityActionProposal combined = known.withSteps(SecurityActionProposal.combine(known.steps(), remaining));
    changed |= !combined.steps().equals(known.steps());
    boolean isNew = next.getIdSecurityActionHint() == null;
    if (isNew) {
      next.seen(hint.getSources(), hint.getLastSeen());
      Evaluation evaluation = chain.evaluate(next, successor, combined, LocalDate.now(ZoneOffset.UTC));
      if (evaluation.state() == SecurityActionHintState.RECORDED && evaluation.successor() == null) {
        return;
      }
    }
    if (isNew || changed) {
      evaluate(next, successor, combined, true, depth);
    }
  }

  // ---- peers

  /**
   * Takes over what the peers know about an instrument. Opens a case when they have recorded an action GT lacks. An
   * answer replaces what the same peer stated before; a peer without an answer keeps its statements. An instrument GT
   * has already replaced gets a case only when a peer states another replacement than GT has recorded.
   *
   * @param idSecuritycurrency the instrument
   * @param answers            the answers of the peers
   */
  public void takeOverPeerSteps(Integer idSecuritycurrency, List<PeerAnswer> answers) {
    inOwnTransaction(() -> {
      Security security = securities.findByIdForSecurityAction(idSecuritycurrency).orElse(null);
      if (!isEligible(security)) {
        return;
      }
      if (!chain.successorActions(security).isEmpty()) {
        compareReplacement(security, answers);
        return;
      }
      List<SecurityActionStep> stated = SecurityActionProposal.reachableFrom(answers.stream()
          .flatMap(answer -> answer.steps().stream().map(step -> step.withOrigins(List.of(answer.domain())))).toList(),
          security.getIsin(), security.getCurrency(), null);
      boolean exists = hints.findForUpdate(idSecuritycurrency).isPresent();
      if (!exists && stated.isEmpty()) {
        return;
      }
      SecurityActionHint hint = openCase(security);
      SecurityActionProposal known = readProposal(hint);
      List<SecurityActionStep> all = SecurityActionProposal.combine(withoutReplacedStatements(known.steps(), answers),
          stated);
      List<SecurityActionStep> reachable = SecurityActionProposal.reachableFrom(all, security.getIsin(),
          security.getCurrency(), null);
      // A step a public source proves stays even when the one before it is unknown, which the evaluation reports
      SecurityActionProposal combined = known
          .withSteps(all.stream().filter(step -> !step.evidence().isEmpty() || reachable.contains(step)).toList());
      boolean missing = !chain.evaluate(hint, security, combined, LocalDate.now(ZoneOffset.UTC)).next().isEmpty();
      if (!stated.isEmpty() && missing) {
        hint.seen(SecurityActionHint.SOURCE_GTNET, now());
      }
      if (exists || missing) {
        evaluate(hint, security, combined, !combined.steps().equals(known.steps()), 0);
      }
    });
  }

  /** Compares what the peers state about the end of a replaced instrument with the action GT has recorded for it. */
  private void compareReplacement(Security security, List<PeerAnswer> answers) {
    List<SecurityActionStep> stated = answers.stream()
        .flatMap(answer -> answer.steps().stream().filter(SecurityActionStep::endsInstrument)
            .filter(step -> step.startsAt(security.getIsin(), security.getCurrency()))
            .map(step -> step.withOrigins(List.of(answer.domain()))))
        .toList();
    boolean contradicted = !chain
        .conflictOf(security, SecurityActionProposal.EMPTY.withSteps(SecurityActionProposal.combine(List.of(), stated)))
        .reported().isEmpty();
    if (!contradicted && hints.findForUpdate(security.getIdSecuritycurrency()).isEmpty()) {
      return;
    }
    SecurityActionHint hint = openCase(security);
    SecurityActionProposal known = readProposal(hint);
    List<SecurityActionStep> kept = known.steps().stream()
        .flatMap(step -> step.endsInstrument() && step.startsAt(security.getIsin(), security.getCurrency())
            ? withoutReplacedStatements(List.of(step), answers).stream()
            : Stream.of(step))
        .toList();
    SecurityActionProposal combined = known.withSteps(SecurityActionProposal.combine(kept, stated));
    boolean changed = !combined.steps().equals(known.steps());
    if (contradicted) {
      hint.seen(SecurityActionHint.SOURCE_GTNET, now());
    }
    if (contradicted || changed) {
      evaluate(hint, security, combined, changed, 0);
    }
  }

  private static List<SecurityActionStep> withoutReplacedStatements(List<SecurityActionStep> steps,
      List<PeerAnswer> answers) {
    List<SecurityActionStep> kept = new ArrayList<>();
    for (SecurityActionStep step : steps) {
      List<String> origins = step.origins().stream()
          .filter(origin -> answers.stream()
              .noneMatch(answer -> answer.domain().equals(origin) && answer.answeredIsins().contains(step.isinOld())))
          .toList();
      SecurityActionStep remaining = step.withOrigins(origins);
      if (remaining.isStated()) {
        kept.add(remaining);
      }
    }
    return kept;
  }

  // ---- research

  /**
   * Stores what a research has found. It replaces the public sources of an earlier one, unless it has settled nothing.
   *
   * @param idHint      the case
   * @param isinOld     ISIN of the instrument when the research started
   * @param isinTarget  reported ISIN when the research started, null without one
   * @param steps       the proved steps
   * @param presentIsin present ISIN according to the research, which becomes the target of a case without one; may be
   *                    null
   * @param research    the outcome
   * @return false when the case is settled or its target has changed; nothing is stored then
   */
  public boolean takeOverResearch(Integer idHint, String isinOld, String isinTarget, List<SecurityActionStep> steps,
      String presentIsin, SecurityActionResearch research) {
    Integer idSecuritycurrency = hints.findIdSecuritycurrency(idHint).orElse(null);
    if (idSecuritycurrency == null) {
      return false;
    }
    AtomicBoolean stored = new AtomicBoolean();
    inOwnTransaction(() -> {
      Security security = securities.findByIdForSecurityAction(idSecuritycurrency).orElse(null);
      SecurityActionHint hint = security == null ? null : hints.findForUpdate(idSecuritycurrency).orElse(null);
      stored.set(isUnchanged(hint, idHint, isinOld, isinTarget));
      if (stored.get()) {
        SecurityActionProposal known = readProposal(hint);
        List<SecurityActionStep> kept = research.outcome() == SecurityActionResearchOutcome.UNCLEAR ? known.steps()
            : known.stepsWithoutEvidence();
        if (isinTarget == null && presentIsin != null) {
          setTarget(hint, presentIsin);
        }
        evaluate(hint, security, known.withSteps(SecurityActionProposal.combine(kept, steps)).withResearch(research),
            true, 0);
      }
    });
    return stored.get();
  }

  /**
   * Adds the steps that the research of an instrument defect has proved. Opens a case without a reported ISIN when GT
   * lacks one of them, and adds them to a case that exists. Runs in the transaction of the caller, who stores the other
   * findings with it and has locked the instrument.
   *
   * @param security the locked instrument
   * @param steps    the proved steps
   * @param research the outcome of the research
   * @return true when the case is open afterwards; false without a missing step and for a case that stays dismissed
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean takeOverDefectResearch(Security security, List<SecurityActionStep> steps,
      SecurityActionResearch research) {
    if (steps.isEmpty() || !isEligible(security) || !chain.successorActions(security).isEmpty()) {
      return false;
    }
    boolean exists = hints.findForUpdate(security.getIdSecuritycurrency()).isPresent();
    SecurityActionHint hint = openCase(security);
    SecurityActionProposal known = readProposal(hint);
    SecurityActionProposal combined = known.withSteps(SecurityActionProposal.combine(known.steps(), steps))
        .withResearch(research);
    boolean missing = !chain.evaluate(hint, security, combined, LocalDate.now(ZoneOffset.UTC)).next().isEmpty();
    if (missing) {
      hint.seen(SecurityActionHint.SOURCE_RESEARCH, now());
    }
    if (exists || missing) {
      evaluate(hint, security, combined, true, 0);
    }
    return (exists || missing) && hint.getState().isUnsettled();
  }

  /** Whether a case is still the one a research has started for. */
  public static boolean isUnchanged(SecurityActionHint hint, Integer idHint, String isinOld, String isinTarget) {
    return hint != null && hint.getIdSecurityActionHint().equals(idHint) && hint.getState().isUnsettled()
        && hint.getIsinOld().equals(isinOld) && Objects.equals(hint.getIsinTarget(), isinTarget);
  }

  /**
   * Removes the outcome of the latest research, its public sources and the steps that rest on them alone.
   *
   * @param idHint   the case
   * @param revision the revision the request is based on
   * @throws ResponseStatusException with status 409 when the case has changed
   */
  public void discardResearch(Integer idHint, Integer revision) {
    changeLocked(idHint, (security, hint) -> {
      if (!Objects.equals(hint.getRevision(), revision)) {
        throw changed();
      }
      SecurityActionProposal known = readProposal(hint);
      evaluate(hint, security, known.withSteps(known.stepsWithoutEvidence()).withResearch(null), true, 0);
    });
  }

  /**
   * Runs a change of a case in a transaction of its own that starts with the locks of the instrument and the case, so
   * that everything read afterwards is as recent as the locks.
   *
   * @param idHint the case
   * @param change receives the locked instrument and case
   * @throws ResponseStatusException with status 409 when the case no longer exists
   */
  public void changeLocked(Integer idHint, BiConsumer<Security, SecurityActionHint> change) {
    Integer idSecuritycurrency = hints.findIdSecuritycurrency(idHint).orElseThrow(SecurityActionHintService::changed);
    inOwnTransaction(() -> {
      Security security = securities.findByIdForSecurityAction(idSecuritycurrency)
          .orElseThrow(SecurityActionHintService::changed);
      change.accept(security, hints.findForUpdate(idSecuritycurrency).orElseThrow(SecurityActionHintService::changed));
    });
  }

  // ---- administrator

  /**
   * Records an action from a case, in one transaction with the check that the case is still the one the administrator
   * has seen. A refused request leaves nothing behind. The reports of the case count as decided, so that a variant the
   * administrator has not chosen does not return as a contradiction to the recorded action.
   *
   * <p>
   * READ_COMMITTED, because a price load may commit a change of the successor or of a predecessor while this
   * transaction runs. Under REPEATABLE READ MariaDB would refuse to lock such a row (error 1020).
   * </p>
   *
   * @param reference     the case and the step
   * @param idSecurityOld the instrument the action starts from
   * @param recording     records the action within the transaction
   * @return the recorded action
   * @throws ResponseStatusException with status 409 when the case has changed or belongs to another instrument
   */
  @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
  public SecurityAction recordFromCase(CaseReference reference, Integer idSecurityOld,
      Callable<SecurityAction> recording) throws Exception {
    // The first statement of the transaction, so that everything read afterwards is as recent as the lock
    Security security = securities.findByIdForSecurityAction(idSecurityOld).orElse(null);
    SecurityActionHint hint = security == null ? null : hints.findForUpdate(idSecurityOld).orElse(null);
    if (hint == null || !hint.getIdSecurityActionHint().equals(reference.idHint())
        || !Objects.equals(hint.getRevision(), reference.revision()) || reference.stepKey() != null
            && evaluate(hint, security).next().stream().noneMatch(step -> step.key().equals(reference.stepKey()))) {
      throw changed();
    }
    SecurityActionProposal seen = readProposal(hint);
    writeProposal(hint, seen.withDismissedKeys(seen.stepKeys()));
    hints.save(hint);
    return recording.call();
  }

  /**
   * Dismisses or reopens a case.
   *
   * @param idHint   the case
   * @param revision the revision the decision is based on
   * @param reason   the reason to dismiss it, null to reopen it
   * @throws ResponseStatusException with status 409 when the case has changed or its state does not allow the decision
   */
  @Transactional
  public void decide(Integer idHint, Integer revision, SecurityActionHintReason reason) {
    Integer idSecuritycurrency = hints.findIdSecuritycurrency(idHint).orElseThrow(SecurityActionHintService::changed);
    Security security = securities.findByIdForSecurityAction(idSecuritycurrency).orElseThrow();
    SecurityActionHint hint = hints.findForUpdate(idSecuritycurrency).orElseThrow(SecurityActionHintService::changed);
    if (!Objects.equals(hint.getRevision(), revision)
        || !(reason == null ? hint.getState() == SecurityActionHintState.DISMISSED : hint.getState().isUnsettled())) {
      throw changed();
    }
    SecurityActionProposal proposal = readProposal(hint);
    if (reason == null) {
      withdrawDecision(hint);
      evaluate(hint, security, proposal.withDismissedKeys(Set.of()), true, 0);
    } else {
      hint.setState(SecurityActionHintState.DISMISSED);
      hint.setDecision(reason, now());
      evaluate(hint, security, proposal.withDismissedKeys(proposal.stepKeys()), true, 0);
    }
  }

  /** The current evaluation of a stored case, without changing it. */
  public Evaluation evaluate(SecurityActionHint hint, Security security) {
    return chain.evaluate(hint, security, readProposal(hint), LocalDate.now(ZoneOffset.UTC));
  }

  /**
   * The steps of a stored case that can be recorded one after the other without a form.
   *
   * @see SecurityActionChainService#consecutiveSteps
   */
  public List<SecurityActionStep> recordableSteps(SecurityActionHint hint, Security security) {
    return chain.consecutiveSteps(security, evaluate(hint, security), readProposal(hint),
        LocalDate.now(ZoneOffset.UTC));
  }

  /**
   * Stores with a locked case which steps an administrator has chosen for recording. The revision stays, because the
   * case itself has not changed.
   *
   * @param hint   the locked case
   * @param choice the choice, which replaces an earlier one; null removes it
   */
  void storeChoice(SecurityActionHint hint, Choice choice) {
    writeProposal(hint, readProposal(hint).withChosen(choice));
    hints.save(hint);
  }

  /** @return the refusal of a request that is based on an older state of a case */
  public static ResponseStatusException changed() {
    return new ResponseStatusException(HttpStatus.CONFLICT, CHANGED_KEY);
  }

  // ---- proposal

  /** The proposal of a case; one that cannot be read counts as empty, because every source can state it again. */
  public SecurityActionProposal readProposal(SecurityActionHint hint) {
    if (hint.getResultJson() == null) {
      return SecurityActionProposal.EMPTY;
    }
    try {
      return objectMapper.readValue(hint.getResultJson(), SecurityActionProposal.class);
    } catch (RuntimeException e) {
      log.warn("The proposal of case {} cannot be read: {}", hint.getIdSecurityActionHint(), e.getMessage());
      return SecurityActionProposal.EMPTY;
    }
  }

  private void writeProposal(SecurityActionHint hint, SecurityActionProposal proposal) {
    String json = objectMapper.writeValueAsString(proposal);
    if (json.getBytes(StandardCharsets.UTF_8).length > MAX_RESULT_BYTES) {
      json = objectMapper.writeValueAsString(proposal.firstStepOnly());
    }
    hint.setResultJson(json);
  }
}
