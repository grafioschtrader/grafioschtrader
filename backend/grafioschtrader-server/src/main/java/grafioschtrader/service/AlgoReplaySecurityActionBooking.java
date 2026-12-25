package grafioschtrader.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.common.DataHelper;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.AlgoTradingRepository;
import grafioschtrader.repository.HoldCashaccountBalanceJpaRepository;
import grafioschtrader.repository.HoldSecurityaccountSecurityJpaRepository;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityaccountJpaRepository;
import grafioschtrader.repository.SimulationSourceRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.AlgoReplayInputs.ReplayAction;
import grafioschtrader.service.AlgoReplayInputs.ReplayAllotment;
import grafioschtrader.service.SpinOffLegs.ChildLeg;
import grafioschtrader.service.SpinOffLegs.TargetInput;
import jakarta.persistence.EntityManager;

/**
 * Books a security action into the ledger of a simulation environment: the same legs as in the portfolio of a client,
 * at the prices and rates captured with the run.
 *
 * <p>
 * The apply services of a client are not used. They depend on the signed-in user, count the application as one of a
 * client and leave the rebuild of the holdings to a task, which would come too late for the remaining steps of the day.
 * The legs therefore bypass the ordinary write path like those of the apply services, and the holdings of the
 * environment are rebuilt in the same database transaction.
 * </p>
 */
@Service
public class AlgoReplaySecurityActionBooking {

  /** Failure of a run whose action was changed or deleted after its inputs were captured. */
  static final String ACTION_CHANGED = "gt.simulation.run.action.changed";

  private final AlgoTradingRepository environments;
  private final SecurityActionJpaRepository actions;
  private final SecurityActionApplicationJpaRepository applications;
  private final SimulationSourceRepository source;
  private final TransactionJpaRepository transactions;
  private final SecurityaccountJpaRepository securityaccounts;
  private final HoldSecurityaccountSecurityJpaRepository securityHoldings;
  private final HoldCashaccountBalanceJpaRepository cashHoldings;
  private final SecurityActionSupport support;
  private final GlobalparametersService parameters;
  private final EntityManager entityManager;
  private final TransactionTemplate transactionTemplate;

  public AlgoReplaySecurityActionBooking(AlgoTradingRepository environments, SecurityActionJpaRepository actions,
      SecurityActionApplicationJpaRepository applications, SimulationSourceRepository source,
      TransactionJpaRepository transactions, SecurityaccountJpaRepository securityaccounts,
      HoldSecurityaccountSecurityJpaRepository securityHoldings, HoldCashaccountBalanceJpaRepository cashHoldings,
      SecurityActionSupport support, GlobalparametersService parameters, EntityManager entityManager,
      TransactionTemplate transactionTemplate) {
    this.environments = environments;
    this.actions = actions;
    this.applications = applications;
    this.source = source;
    this.transactions = transactions;
    this.securityaccounts = securityaccounts;
    this.securityHoldings = securityHoldings;
    this.cashHoldings = cashHoldings;
    this.support = support;
    this.parameters = parameters;
    this.entityManager = entityManager;
    this.transactionTemplate = transactionTemplate;
  }

  /**
   * What was booked in one securities account.
   *
   * @param parentUnits the entitled units of the old security
   * @param cashChange  the sum of all legs on the cash account, 0 for a spin-off
   * @param currency    the currency of the cash account
   */
  record Booked(Integer idSecurityaccount, double parentUnits, double cashChange, String currency) {
  }

  /**
   * Books a spin-off for every securities account that held the parent before the ex-date. Everything is written in one
   * database transaction, so an error leaves nothing behind.
   *
   * @param state  the run
   * @param action the captured spin-off
   * @return the booked accounts, empty when the environment did not hold the parent
   * @throws IllegalArgumentException when the recorded action no longer equals the captured one
   */
  List<Booked> bookSpinOff(AlgoReplayState state, ReplayAction action) {
    return transactionTemplate.execute(_ -> {
      environments.lockTenant(state.idTenant());
      SecurityAction recorded = lockUnchanged(state, action);
      Map<Integer, Double> entitled = SpinOffApplyService.entitlement(
          source.transactions(state.idTenant(), action.date()).stream()
              .filter(t -> t.getSecurity() != null && action.idOld().equals(t.getSecurity().getId())).toList(),
          state.splitsOf(action.idOld()), action.date());
      if (entitled.isEmpty()) {
        return List.of();
      }
      transactions.throwWhenTransactionLimitReached(state.idTenant(),
          (2 + action.allotments().size()) * entitled.size());
      SecurityActionApplication application = saveApplication(state, recorded);
      List<Booked> booked = new ArrayList<>();
      entitled.forEach((idSecurityaccount, units) -> {
        List<Transaction> legs = spinOffLegs(state, action, recorded, application.getId(), idSecurityaccount, units);
        booked.add(save(state, action, application, idSecurityaccount, units, legs));
      });
      rebuildHoldings(state.idTenant());
      return booked;
    });
  }

  /** Locks the recorded action, after the environment as in the apply services, and compares it with the capture. */
  private SecurityAction lockUnchanged(AlgoReplayState state, ReplayAction action) {
    return actions.findByIdForUpdate(action.id()).filter(recorded -> {
      entityManager.refresh(recorded);
      return isUnchanged(recorded, action);
    }).orElseThrow(() -> new IllegalArgumentException(
        ACTION_CHANGED + ": " + action.date() + " " + state.securities.get(action.idOld()).getName()));
  }

  private static boolean isUnchanged(SecurityAction recorded, ReplayAction action) {
    record Target(Integer idSecurity, int fromFactor, int toFactor) {
    }
    Set<Target> recordedTargets = recorded.getAllotments().stream()
        .map(a -> new Target(a.getSecurityNew().getId(), a.getFromFactor(), a.getToFactor()))
        .collect(Collectors.toSet());
    Set<Target> capturedTargets = action.allotments().stream()
        .map(a -> new Target(a.idSecurity(), a.fromFactor(), a.toFactor())).collect(Collectors.toSet());
    Security successor = recorded.getSecurityNew();
    return recorded.getActionType() == action.type() && recorded.getActionDate().equals(action.date())
        && recorded.getSecurityOld().getId().equals(action.idOld())
        && Objects.equals(successor == null ? null : successor.getId(), action.idNew())
        && Objects.equals(recorded.getCashAmount(), action.cashAmount())
        && Objects.equals(recorded.getFractionPrice(), action.fractionPrice())
        && recordedTargets.equals(capturedTargets);
  }

  private SecurityActionApplication saveApplication(AlgoReplayState state, SecurityAction recorded) {
    SecurityActionApplication application = new SecurityActionApplication();
    application.setSecurityAction(recorded);
    application.setIdTenant(state.idTenant());
    application.setAppliedTime(LocalDateTime.now());
    application.setReversed(false);
    return applications.save(application);
  }

  /** The legs of one securities account, with the amounts the apply service would book and no withheld tax. */
  private List<Transaction> spinOffLegs(AlgoReplayState state, ReplayAction action, SecurityAction recorded,
      Integer idApplication, Integer idSecurityaccount, double units) {
    Securityaccount account = securityaccounts.findByIdSecuritycashAccountAndIdTenant(idSecurityaccount,
        state.idTenant());
    String parentCurrency = recorded.getSecurityOld().getCurrency();
    Cashaccount cash = support.preferredCashaccount(account.getPortfolio().getId(), parentCurrency);
    SpinOffLegs.Rate parentRate = action.rate(parentCurrency, cash.getCurrency(), action.date());
    List<TargetInput> targets = action.allotments().stream()
        .map(t -> new TargetInput(t.idSecurity(), t.ratio(), t.price(),
            action.rate(t.currency(), parentCurrency, t.priceDate()).multiplier(),
            action.rate(t.currency(), cash.getCurrency(), action.date()).multiplier()))
        .toList();
    SpinOffLegs.Amounts amounts = SpinOffLegs.amounts(units, action.oldPrice(), targets, parentRate.multiplier(),
        parameters.getPrecisionForCurrency(cash.getCurrency()));
    List<ChildLeg> children = new ArrayList<>();
    for (int i = 0; i < targets.size(); i++) {
      ReplayAllotment target = action.allotments().get(i);
      children.add(new ChildLeg(recorded.findAllotment(target.idSecurity()).getSecurityNew(), units * target.ratio(),
          target.price(), action.rate(target.currency(), cash.getCurrency(), action.date()), amounts.child()[i],
          amounts.roundingDiff()[i], 0));
    }
    return SpinOffLegs.book(recorded, state.idTenant(), idApplication, cash, idSecurityaccount, units,
        action.oldPrice(), SpinOffLegs.theoreticalParentClose(action.oldPrice(), targets), amounts.sale(),
        amounts.repurchase(), parentRate, children);
  }

  /** Saves the legs of one securities account; the first pair is entered in the application. */
  private Booked save(AlgoReplayState state, ReplayAction action, SecurityActionApplication application,
      Integer idSecurityaccount, double units, List<Transaction> legs) {
    for (int i = 0; i < legs.size(); i++) {
      legs.get(i).setSimulationOpening(false);
      legs.get(i).setAlgoFillId(
          state.run.getIdSimulationResult() + ":A:" + action.id() + ":" + idSecurityaccount + ":" + (i + 1));
    }
    List<Transaction> saved = transactions.saveAll(legs);
    if (application.getIdTransactionSell() == null) {
      application.setIdTransactionSell(saved.get(0).getId());
      application.setIdTransactionBuy(saved.get(1).getId());
    }
    String currency = saved.getFirst().getCashaccount().getCurrency();
    double cashChange = DataHelper.round(saved.stream().mapToDouble(Transaction::getCashaccountAmount).sum(),
        parameters.getPrecisionForCurrency(currency));
    return new Booked(idSecurityaccount, units, cashChange, currency);
  }

  /**
   * Rebuilds the holdings the next step of the day reads. The rebuild deletes and inserts natively, so no holding of
   * an earlier step may stay managed.
   */
  private void rebuildHoldings(Integer idTenant) {
    entityManager.flush();
    entityManager.clear();
    securityHoldings.createSecurityHoldingsEntireByTenant(idTenant);
    cashHoldings.createCashaccountBalanceEntireByTenant(idTenant);
  }
}
