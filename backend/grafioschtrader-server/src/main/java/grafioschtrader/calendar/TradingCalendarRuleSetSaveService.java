package grafioschtrader.calendar;

import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertySelectiveUpdatableOrWhenNull;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.exceptions.ResourceNotFoundException;
import grafiosch.service.DailyLimitService;
import grafiosch.service.EntityLimitService;
import grafiosch.service.ProposeChangeService;
import grafiosch.types.OperationType;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.entities.TradingCalendarRuleSet;
import grafioschtrader.repository.RuleSetViolation;
import grafioschtrader.repository.TradingCalendarRuleSetJpaRepository;
import grafioschtrader.repository.TradingCalendarRuleSetJpaRepository.IdExtends;

/**
 * Saves rule sets that do not come from the edit dialog. The rights are those of the dialog: everybody may create one,
 * and who may not change a stored one saves a data change request instead.
 *
 * <p>
 * Nothing is saved that differs from a published year, or that no longer is what the user agreed to: the check is
 * repeated under a lock, and its hash must be the one the user saw. What changes nothing costs nothing, not even with
 * an exhausted budget.
 * </p>
 */
@Service
public class TradingCalendarRuleSetSaveService {

  private static final String ENTITY_NAME = TradingCalendarRuleSet.class.getSimpleName();
  private static final Set<Class<? extends Annotation>> UPDATE_LEVELS = Set
      .of(PropertySelectiveUpdatableOrWhenNull.class, PropertyAlwaysUpdatable.class);

  private final TradingCalendarRuleSetJpaRepository ruleSets;
  private final TradingCalendarRuleSetCheckService checkService;
  private final ProposeChangeService proposeChangeService;
  private final DailyLimitService dailyLimits;
  private final EntityLimitService entityLimits;
  private final TransactionTemplate transaction;

  public TradingCalendarRuleSetSaveService(TradingCalendarRuleSetJpaRepository ruleSets,
      TradingCalendarRuleSetCheckService checkService, ProposeChangeService proposeChangeService,
      DailyLimitService dailyLimits, EntityLimitService entityLimits, PlatformTransactionManager transactionManager) {
    this.ruleSets = ruleSets;
    this.checkService = checkService;
    this.proposeChangeService = proposeChangeService;
    this.dailyLimits = dailyLimits;
    this.entityLimits = entityLimits;
    this.transaction = new TransactionTemplate(transactionManager);
    // After waiting for the lock the state of the other transaction must be visible
    this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
  }

  /** What became of a rule set. */
  public enum Outcome {
    CREATED, UPDATED,
    /** A request to change the rule set was saved, the stored one is still the old one. */
    PROPOSED_CHANGE,
    /** The stored rule set already has this content. */
    UNCHANGED_STORED,
    /** The user already has an open request with this content. */
    UNCHANGED_REQUESTED
  }

  /**
   * The result of saving.
   *
   * @param ruleSet          the stored rule set
   * @param calendarsRebuilt whether the calendars of stock exchanges are calculated anew
   */
  public record SaveResult(Outcome outcome, TradingCalendarRuleSet ruleSet, boolean calendarsRebuilt) {
  }

  /** The repeated check does not allow saving. */
  public static class NotSavableException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final transient List<RuleSetCheck.Finding> findings;

    NotSavableException(List<RuleSetCheck.Finding> findings) {
      super("The rule set is not savable");
      this.findings = findings;
    }

    public List<RuleSetCheck.Finding> getFindings() {
      return findings;
    }
  }

  @FunctionalInterface
  private interface Saving {
    SaveResult run() throws Exception;
  }

  /**
   * Saves a new rule set and never replaces one.
   *
   * @param draft          the draft
   * @param publishedYears the published years it was checked with
   * @param checkHash      the hash of that check
   * @param user           the user of the security context
   * @throws NotSavableException                                  when the check finds an error or compares no year
   * @throws GeneralNotTranslatedWithArgumentsException           when something changed since the check, or the user
   *                                                              may not have another rule set
   * @throws grafiosch.exceptions.LimitEntityTransactionException when the changes of the day are used up
   */
  public SaveResult create(TradingCalendarRuleSetDraft draft, List<PublishedYear> publishedYears, String checkHash,
      User user) throws Exception {
    return inTransaction(draft, null, () -> {
      lock(null, draft.idExtendsRuleSet());
      Optional<TradingCalendarRuleSet> stored = ruleSets.findByName(draft.name());
      if (stored.isPresent() && draft.equals(TradingCalendarRuleSetDraft.of(stored.get()))) {
        return new SaveResult(Outcome.UNCHANGED_STORED, stored.get(), false);
      }
      TradingCalendarRuleSet ruleSet = draft.toRuleSet(null);
      requireAgreed(ruleSet, publishedYears, checkHash);
      dailyLimits.check(user, ENTITY_NAME, 1);
      // A new rule set is added outside the generic create, so the lifetime cap is checked here
      if (!entityLimits.fitsWithinLimit(user, LimitKeyConfig.KEY_TRADING_CALENDAR_RULE_SET, null, 1)) {
        throw new GeneralNotTranslatedWithArgumentsException("gt.calendar.rule.max.rule.sets", null);
      }
      TradingCalendarRuleSet saved = ruleSets.saveOnlyAttributes(ruleSet, null, UPDATE_LEVELS);
      dailyLimits.log(user.getIdUser(), ENTITY_NAME, OperationType.ADD, 1);
      return new SaveResult(Outcome.CREATED, saved, false);
    });
  }

  /**
   * Changes a stored rule set or saves a request for it.
   *
   * @param id     the stored rule set
   * @param reason the reason of a data change request
   * @throws TradingCalendarRuleSetDraft.MicFixedException when the draft changes the MIC of the stored rule set
   * @see #create(TradingCalendarRuleSetDraft, List, String, User)
   */
  public SaveResult update(Integer id, TradingCalendarRuleSetDraft draft, List<PublishedYear> publishedYears,
      String checkHash, String reason, User user) throws Exception {
    return inTransaction(draft, id, () -> {
      TradingCalendarRuleSet stored = lock(id, draft.idExtendsRuleSet());
      if (draft.equals(TradingCalendarRuleSetDraft.of(stored))) {
        return new SaveResult(Outcome.UNCHANGED_STORED, stored, false);
      }
      TradingCalendarRuleSet changed = draft.toRuleSet(stored);
      boolean savesDirectly = UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, stored);
      if (!savesDirectly
          && proposeChangeService.isChangeAlreadyProposed(user.getIdUser(), changed, stored, UPDATE_LEVELS)) {
        return new SaveResult(Outcome.UNCHANGED_REQUESTED, stored, false);
      }
      requireAgreed(changed, publishedYears, checkHash);
      dailyLimits.check(user, ENTITY_NAME, 1);
      SaveResult result;
      if (savesDirectly) {
        boolean calendarsRebuilt = !Objects.equals(stored.getRuleYaml(), changed.getRuleYaml())
            || !Objects.equals(stored.getIdExtendsRuleSet(), changed.getIdExtendsRuleSet());
        result = new SaveResult(Outcome.UPDATED, ruleSets.saveOnlyAttributes(changed, stored, UPDATE_LEVELS),
            calendarsRebuilt);
      } else {
        proposeChangeService.proposeChange(changed, stored, stored, UPDATE_LEVELS, reason);
        result = new SaveResult(Outcome.PROPOSED_CHANGE, stored, false);
      }
      dailyLimits.log(user.getIdUser(), ENTITY_NAME, OperationType.UPDATE, 1);
      return result;
    });
  }

  /** Runs the saving, and explains a conflict with somebody who saved at the same moment. */
  private SaveResult inTransaction(TradingCalendarRuleSetDraft draft, Integer id, Saving saving) throws Exception {
    try {
      return transaction.execute(_ -> {
        try {
          return saving.run();
        } catch (RuntimeException e) {
          throw e;
        } catch (Exception e) {
          throw new CheckedException(e);
        }
      });
    } catch (CheckedException e) {
      throw (Exception) e.getCause();
    } catch (OptimisticLockingFailureException e) {
      throw outdated();
    } catch (DataIntegrityViolationException e) {
      // The name or the MIC was still free when it was checked
      TradingCalendarRuleSet ruleSet = draft.toRuleSet(null);
      ruleSet.setIdTradingCalendarRuleSet(id);
      List<RuleSetViolation> violations = ruleSets.findViolations(ruleSet, id);
      if (violations.isEmpty()) {
        throw e;
      }
      throw violations.getFirst().toException();
    }
  }

  /** Carries a checked exception out of the transaction, which is rolled back. */
  private static class CheckedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    CheckedException(Exception cause) {
      super(cause);
    }
  }

  /**
   * Locks a rule set and every set it will extend.
   *
   * @param id       the rule set, null for a new one
   * @param idParent the set it will extend, or null
   * @return the locked rule set, null for a new one
   */
  private TradingCalendarRuleSet lock(Integer id, Integer idParent) {
    Map<Integer, Integer> parents = ruleSets.findInheritance().stream()
        .collect(Collectors.toMap(IdExtends::getId, IdExtends::getIdExtends));
    Set<Integer> ids = new TreeSet<>();
    if (id != null) {
      ids.add(id);
    }
    Integer current = idParent;
    while (current != null && ids.add(current)) {
      current = parents.get(current);
    }
    List<TradingCalendarRuleSet> locked = ids.isEmpty() ? List.of() : ruleSets.findAllByIdAndLock(ids);
    return id == null ? null
        : locked.stream().filter(ruleSet -> ruleSet.getId().equals(id)).findFirst()
            .orElseThrow(() -> new ResourceNotFoundException(id));
  }

  private void requireAgreed(TradingCalendarRuleSet ruleSet, List<PublishedYear> publishedYears, String checkHash) {
    RuleSetCheck check = checkService.check(ruleSet, publishedYears);
    if (!check.savable()) {
      throw new NotSavableException(check.findings());
    }
    if (!check.checkHash().equals(checkHash)) {
      throw outdated();
    }
  }

  private static GeneralNotTranslatedWithArgumentsException outdated() {
    return new GeneralNotTranslatedWithArgumentsException("gt.calendar.rule.check.outdated", null);
  }
}
