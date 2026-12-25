package grafioschtrader.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.common.DataHelper;
import grafioschtrader.common.DataBusinessHelper;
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
import grafioschtrader.service.IsinChangeLegs.OwnerUnits;
import grafioschtrader.service.SpinOffLegs.ChildLeg;
import grafioschtrader.service.SpinOffLegs.TargetInput;
import grafioschtrader.types.SecurityActionType;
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
   * What an ISIN change booked in one securities account.
   *
   * @param account        the booked account
   * @param successorUnits the converted units, the sold fraction included
   * @param cashaccount    the settlement account
   * @param fractions      the sold fraction by owner, empty when none was sold
   */
  record Converted(Booked account, double successorUnits, Cashaccount cashaccount, List<OwnerUnits> fractions) {

    /** The units of the successor the account holds afterwards. */
    double remainingUnits() {
      return successorUnits - soldFraction();
    }

    double soldFraction() {
      return fractions.stream().mapToDouble(OwnerUnits::units).sum();
    }
  }

  /**
   * What a merger booked in one securities account.
   *
   * @param account the booked account
   * @param amounts the amounts and units of its legs
   */
  record Merged(Booked account, MergerLegs.Amounts amounts) {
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
      Map<Integer, Double> entitled = entitled(state, action, tradesBefore(state, action));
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

  /**
   * Books an ISIN change for every securities account that held the old security before the action date, in one
   * database transaction like {@link #bookSpinOff}. A fraction settled in cash is determined per securities account and
   * sold by the owners of its units.
   *
   * @param state  the run
   * @param action the captured ISIN change
   * @return the booked accounts, empty when the environment did not hold the old security
   * @throws IllegalArgumentException when the recorded action no longer equals the captured one
   */
  List<Converted> bookIsinChange(AlgoReplayState state, ReplayAction action) {
    return transactionTemplate.execute(_ -> {
      environments.lockTenant(state.idTenant());
      SecurityAction recorded = lockUnchanged(state, action);
      Map<Integer, Double> entitled = entitled(state, action, tradesBefore(state, action));
      if (entitled.isEmpty()) {
        return List.of();
      }
      Map<Integer, List<OwnerUnits>> owners = ownersOf(state, action, entitled);
      int fractions = action.fractionPrice() == null ? 0 : owners.values().stream().mapToInt(List::size).sum();
      transactions.throwWhenTransactionLimitReached(state.idTenant(), 2 * entitled.size() + fractions);
      SecurityActionApplication application = saveApplication(state, recorded);
      List<Converted> converted = new ArrayList<>();
      entitled.forEach((idSecurityaccount, units) -> converted.add(convert(state, action, recorded, application,
          idSecurityaccount, units, owners.get(idSecurityaccount))));
      rebuildHoldings(state.idTenant());
      return converted;
    });
  }

  /** Books sale, purchase and fraction of one securities account and connects the pair. */
  private Converted convert(AlgoReplayState state, ReplayAction action, SecurityAction recorded,
      SecurityActionApplication application, Integer idSecurityaccount, double units, List<OwnerUnits> owners) {
    String currency = recorded.getSecurityOld().getCurrency();
    Cashaccount cash = settlementAccount(state, idSecurityaccount, currency);
    SpinOffLegs.Rate rate = action.rate(currency, cash.getCurrency(), action.date());
    int precision = parameters.getPrecisionForCurrency(cash.getCurrency());
    IsinChangeLegs.Amounts amounts = IsinChangeLegs.amounts(units, action.oldPrice(),
        AlgoReplayInstrumentLine.terms(action), action.fractionPrice(), rate.multiplier(), precision);
    List<OwnerUnits> fractions = IsinChangeLegs.fractionParts(amounts.fraction(), owners);
    List<Transaction> legs = IsinChangeLegs.book(recorded, state.idTenant(), application.getId(), cash,
        idSecurityaccount, units, action.oldPrice(), action.newPrice(), amounts, rate, fractions, precision);
    Booked booked = save(state, action, application, idSecurityaccount, units, legs);
    IsinChangeLegs.connectPair(legs);
    transactions.saveAll(legs.subList(0, 2));
    return new Converted(booked, amounts.successorUnits(), cash, fractions);
  }

  /**
   * Books a merger for every securities account that held the old security before the action date, in one database
   * transaction like {@link #bookSpinOff}.
   *
   * @param state  the run
   * @param action the captured merger
   * @return the booked accounts, empty when the environment did not hold the old security
   * @throws IllegalArgumentException when the recorded action no longer equals the captured one
   */
  List<Merged> bookMerger(AlgoReplayState state, ReplayAction action) {
    return transactionTemplate.execute(_ -> {
      environments.lockTenant(state.idTenant());
      SecurityAction recorded = lockUnchanged(state, action);
      Map<Integer, Double> entitled = entitled(state, action, tradesBefore(state, action));
      if (entitled.isEmpty()) {
        return List.of();
      }
      transactions.throwWhenTransactionLimitReached(state.idTenant(), entitled.values().stream()
          .mapToInt(units -> mergerLegCount(action, units)).sum());
      SecurityActionApplication application = saveApplication(state, recorded);
      List<Merged> merged = new ArrayList<>();
      entitled.forEach((idSecurityaccount, units) -> merged
          .add(merge(state, action, recorded, application, idSecurityaccount, units)));
      rebuildHoldings(state.idTenant());
      return merged;
    });
  }

  private static int mergerLegCount(ReplayAction action, double units) {
    if (action.idNew() == null) {
      return 1;
    }
    return SecurityActionService.fractionToSettle(units * action.mergerRatio(), action.fractionPrice()) > 0 ? 3 : 2;
  }

  /** Books the legs of one securities account and connects sale and purchase when the merger has a successor. */
  private Merged merge(AlgoReplayState state, ReplayAction action, SecurityAction recorded,
      SecurityActionApplication application, Integer idSecurityaccount, double units) {
    String oldCurrency = recorded.getSecurityOld().getCurrency();
    Cashaccount cash = settlementAccount(state, idSecurityaccount, oldCurrency);
    SpinOffLegs.Rate oldRate = action.rate(oldCurrency, cash.getCurrency(), action.date());
    SpinOffLegs.Rate newRate = new SpinOffLegs.Rate(null, 1);
    double newToOld = 1;
    double close = 0;
    if (recorded.getSecurityNew() != null) {
      String newCurrency = recorded.getSecurityNew().getCurrency();
      newRate = action.rate(newCurrency, cash.getCurrency(), action.date());
      newToOld = action.rate(newCurrency, oldCurrency, action.date()).multiplier();
      close = action.newPrice();
    }
    MergerLegs.Amounts amounts = MergerLegs.amounts(units, action.cashAmount() == null ? 0 : action.cashAmount(),
        action.mergerRatio(), close, action.fractionPrice(), oldRate.multiplier(), newRate.multiplier(), newToOld,
        parameters.getPrecisionForCurrency(cash.getCurrency()));
    List<Transaction> legs = MergerLegs.book(recorded, state.idTenant(), application.getId(), cash, idSecurityaccount,
        units, close, amounts, oldRate, newRate);
    Booked booked = save(state, action, application, idSecurityaccount, units, legs);
    if (legs.size() > 1) {
      IsinChangeLegs.connectPair(legs);
      transactions.saveAll(legs.subList(0, 2));
    }
    return new Merged(booked, amounts);
  }

  /** The strategies that own units of the old security by securities account, units without a strategy last. */
  private Map<Integer, List<OwnerUnits>> ownersOf(AlgoReplayState state, ReplayAction action,
      Map<Integer, Double> entitled) {
    List<Transaction> ledger = source.transactions(state.idTenant(), action.date());
    Map<Integer, List<OwnerUnits>> owners = new HashMap<>();
    Map<Integer, Double> unassigned = new HashMap<>(entitled);
    ledger.stream().map(Transaction::getIdAlgoStrategy).filter(Objects::nonNull).distinct().sorted()
        .forEach(idAlgoStrategy -> state.strategyUnits(ledger, action.idOld(), idAlgoStrategy, action.date())
            .forEach((idSecurityaccount, units) -> {
              owners.computeIfAbsent(idSecurityaccount, _ -> new ArrayList<>())
                  .add(new OwnerUnits(idAlgoStrategy, units));
              unassigned.merge(idSecurityaccount, -units, Double::sum);
            }));
    unassigned.forEach((idSecurityaccount, units) -> {
      List<OwnerUnits> parts = owners.computeIfAbsent(idSecurityaccount, _ -> new ArrayList<>());
      if (DataBusinessHelper.round(units) > 0) {
        parts.add(new OwnerUnits(null, units));
      }
    });
    return owners;
  }

  /** The bookings of the old security dated before the action. */
  private List<Transaction> tradesBefore(AlgoReplayState state, ReplayAction action) {
    return source.transactions(state.idTenant(), action.date()).stream()
        .filter(t -> t.getSecurity() != null && action.idOld().equals(t.getSecurity().getId())).toList();
  }

  /** The units per securities account at the end of the day before the action, in the share basis of its date. */
  private static Map<Integer, Double> entitled(AlgoReplayState state, ReplayAction action, List<Transaction> trades) {
    return SpinOffApplyService.entitlement(trades, state.splitsOf(action.idOld()), action.date());
  }

  private Cashaccount settlementAccount(AlgoReplayState state, Integer idSecurityaccount, String currency) {
    Securityaccount account = securityaccounts.findByIdSecuritycashAccountAndIdTenant(idSecurityaccount,
        state.idTenant());
    return support.preferredCashaccount(account.getPortfolio().getId(), currency);
  }

  /** Locks the recorded action, after the environment as in the apply services, and compares it with the capture. */
  private SecurityAction lockUnchanged(AlgoReplayState state, ReplayAction action) {
    return actions.findByIdForUpdate(action.id()).filter(recorded -> {
      entityManager.refresh(recorded);
      return isUnchanged(recorded, action)
          && (action.type() != SecurityActionType.ISIN_CHANGE || hasCapturedRatio(state, recorded, action));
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
        && (action.type() != SecurityActionType.MERGER || Objects.equals(recorded.getFromFactor(), action.fromFactor())
            && Objects.equals(recorded.getToFactor(), action.toFactor()))
        && recordedTargets.equals(capturedTargets);
  }

  /** An ISIN change was captured with its effective ratio, which a split of the same event can supply. */
  private static boolean hasCapturedRatio(AlgoReplayState state, SecurityAction recorded, ReplayAction action) {
    SecurityActionTerms terms = SecurityActionTerms.of(recorded, state.splitsOf(action.idOld()));
    return terms.fromFactor() == action.fromFactor() && terms.toFactor() == action.toFactor()
        && terms.containedInUnits() == action.containedInUnits();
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
    String parentCurrency = recorded.getSecurityOld().getCurrency();
    Cashaccount cash = settlementAccount(state, idSecurityaccount, parentCurrency);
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

  /**
   * Saves the legs of one securities account. The first pair is entered in the application, for a merger in cash only
   * the first sale.
   */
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
      application.setIdTransactionBuy(saved.size() > 1 ? saved.get(1).getId() : null);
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
