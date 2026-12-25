package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;

import grafiosch.exceptions.DataViolation;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.service.AlgoReplayInputs.ReplayAction;
import grafioschtrader.service.AlgoReplayInputs.ReplayAllotment;
import grafioschtrader.service.AlgoReplayInputs.ReplayRate;
import grafioschtrader.service.AlgoReplayInputs.ReplayReason;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpinOffHistoryBasis;

/**
 * Freezes the recorded security actions of a replay before its worker is queued: which instruments they add to the run,
 * their conversion, the prices and exchange rates their bookings need, and why one of them cannot be booked. Prices and
 * rates follow the rules of the services that apply an action to a client.
 */
@Service
public class AlgoReplayActionInputs {

  private final SecurityActionJpaRepository actions;
  private final SecuritysplitJpaRepository splits;
  private final HistoryquoteJpaRepository quotes;
  private final SecurityActionService securityActionService;
  private final SecurityActionSupport support;
  private final SpinOffParentRefreshService parentRefresh;

  public AlgoReplayActionInputs(SecurityActionJpaRepository actions, SecuritysplitJpaRepository splits,
      HistoryquoteJpaRepository quotes, SecurityActionService securityActionService, SecurityActionSupport support,
      SpinOffParentRefreshService parentRefresh) {
    this.actions = actions;
    this.splits = splits;
    this.quotes = quotes;
    this.securityActionService = securityActionService;
    this.support = support;
    this.parentRefresh = parentRefresh;
  }

  /**
   * How an action connects instruments, read from the recorded action during the capture and from the frozen one by the
   * worker, so that both arrive at the same instruments.
   *
   * @param delivered the successor or the spin-off targets, empty for a merger in cash only
   */
  record Link(SecurityActionType type, LocalDate date, Integer idOld, List<Integer> delivered) {

    static Link of(SecurityAction action) {
      return new Link(action.getActionType(), action.getActionDate(), action.getSecurityOld().getIdSecuritycurrency(),
          deliveredBy(action).map(Security::getIdSecuritycurrency).toList());
    }

    static Link of(ReplayAction action) {
      return new Link(action.type(), action.date(), action.idOld(),
          Stream.concat(Stream.ofNullable(action.idNew()),
              action.allotments().stream().map(ReplayAllotment::idSecurity)).toList());
    }
  }

  /**
   * The instruments and actions of one run.
   *
   * @param securities every instrument to capture by its id
   * @param actions    the actions up to the end date whose old security is among them, in the order they are booked
   */
  record Scope(Map<Integer, Security> securities, List<SecurityAction> actions) {
  }

  /**
   * Determines what a run captures.
   *
   * @param tradable   instruments of the opening ledger, the strategy and the standing orders
   * @param references instruments that only the signals of the run observe
   * @param opening    the opening date; only later actions deliver further instruments
   * @param end        the end date; later actions do not concern the run
   */
  Scope scope(Collection<Security> tradable, Collection<Security> references, LocalDate opening, LocalDate end) {
    List<SecurityAction> recorded = actions.findAllByOrderByActionDateDesc().stream()
        .filter(action -> !action.getActionDate().isAfter(end)).toList();
    List<Link> links = recorded.stream().map(Link::of).toList();
    Map<Integer, Security> known = new TreeMap<>();
    recorded.forEach(action -> Stream.concat(Stream.of(action.getSecurityOld()), deliveredBy(action))
        .forEach(security -> known.put(security.getIdSecuritycurrency(), security)));
    Stream.concat(tradable.stream(), references.stream())
        .forEach(security -> known.put(security.getIdSecuritycurrency(), security));
    Set<Integer> ids = connected(tradable.stream().map(Security::getIdSecuritycurrency).toList(), links, opening);
    ids.addAll(withPredecessors(references.stream().map(Security::getIdSecuritycurrency).toList(), links));
    Map<Integer, Security> captured = new TreeMap<>();
    ids.forEach(id -> captured.put(id, known.get(id)));
    // A spin-off entitles the position of the day before, so it precedes an action that ends its parent that day
    return new Scope(captured,
        recorded.stream().filter(action -> ids.contains(action.getSecurityOld().getIdSecuritycurrency()))
            .sorted(Comparator.comparing(SecurityAction::getActionDate)
                .thenComparing(action -> action.getActionType() != SecurityActionType.SPIN_OFF)
                .thenComparing(SecurityAction::getIdSecurityAction))
            .toList());
  }

  /**
   * The instruments a run can come to hold: the given ones, their predecessors by ISIN change, because a strategy may
   * name only the successor while the old security is the one with prices, and what the actions after the opening
   * deliver, followed over at most {@link SecurityActionChain#MAX_STEPS} steps.
   */
  static Set<Integer> connected(Collection<Integer> start, List<Link> links, LocalDate opening) {
    Set<Integer> ids = withPredecessors(start, links);
    for (int step = 0; step < SecurityActionChain.MAX_STEPS; step++) {
      List<Integer> delivered = links.stream()
          .filter(link -> link.date().isAfter(opening) && ids.contains(link.idOld()))
          .flatMap(link -> link.delivered().stream()).toList();
      if (!ids.addAll(delivered)) {
        break;
      }
    }
    return ids;
  }

  private static Set<Integer> withPredecessors(Collection<Integer> start, List<Link> links) {
    Set<Integer> ids = new TreeSet<>(start);
    boolean added = true;
    while (added) {
      added = ids.addAll(links.stream()
          .filter(link -> link.type() == SecurityActionType.ISIN_CHANGE
              && link.delivered().stream().anyMatch(ids::contains))
          .map(Link::idOld).toList());
    }
    return ids;
  }

  private static Stream<Security> deliveredBy(SecurityAction action) {
    return Stream.concat(Stream.ofNullable(action.getSecurityNew()),
        action.getAllotments().stream().map(SecurityActionAllotment::getSecurityNew));
  }

  /**
   * Freezes the actions of a scope. An action dated up to the opening is never booked by the run; it only gets its
   * prices, with which older quotes are converted.
   *
   * @param inputs   the captured instruments of the scope
   * @param scope    the scope
   * @param accounts the securities accounts of the environment, whose portfolios name the settlement currencies
   */
  List<ReplayAction> capture(AlgoReplayInputs.Snapshot inputs, Scope scope, List<Securityaccount> accounts,
      LocalDate opening, LocalDate end) {
    Set<Integer> portfolios = new TreeSet<>();
    accounts.forEach(account -> portfolios.add(account.getPortfolio().getId()));
    return scope.actions().stream().map(action -> {
      Draft draft = new Draft(action);
      boolean booked = action.getActionDate().isAfter(opening);
      if (booked) {
        checkInstruments(draft, inputs, scope);
      }
      switch (action.getActionType()) {
      case ISIN_CHANGE -> isinChange(draft, end);
      case SPIN_OFF -> spinOff(draft, end);
      case MERGER -> merger(draft, end);
      }
      if (booked) {
        draft.attempt(() -> settlementRates(draft, portfolios));
      }
      return draft.freeze();
    }).toList();
  }

  /** Refuses an action whose instruments a replay cannot hold or whose old security is delivered on the same day. */
  private static void checkInstruments(Draft draft, AlgoReplayInputs.Snapshot inputs, Scope scope) {
    SecurityAction action = draft.action;
    Security old = action.getSecurityOld();
    boolean deliveredSameDay = scope.actions().stream()
        .anyMatch(other -> other != action && other.getActionDate().equals(action.getActionDate())
            && SecurityActionChain.leadsTo(other, old.getIdSecuritycurrency()));
    if (deliveredSameDay
        || deliveredBy(action).anyMatch(s -> !scope.securities().containsKey(s.getIdSecuritycurrency()))) {
      draft.refuse("gt.simulation.action.chain", old.getName());
    }
    Stream.concat(Stream.of(old), deliveredBy(action))
        .filter(security -> inputs.excluded(security.getIdSecuritycurrency())).findFirst()
        .ifPresent(security -> draft.refuse("gt.simulation.action.excluded", security.getName()));
    if (inputs.generateBondCoupons()) {
      deliveredBy(action).filter(AlgoReplayActionInputs::isBondWithoutTerms).findFirst()
          .ifPresent(security -> draft.refuse("gt.simulation.action.coupon", security.getName()));
    }
  }

  private static boolean isBondWithoutTerms(Security security) {
    if (!AlgoReplayInputs.isDirectBond(security)) {
      return false;
    }
    try {
      new AlgoReplayCouponSchedule(AlgoReplayInputs.couponTerms(security));
      return false;
    } catch (IllegalArgumentException _) {
      return true;
    }
  }

  private void isinChange(Draft draft, LocalDate end) {
    SecurityAction action = draft.action;
    LocalDate date = action.getActionDate();
    SecurityActionTerms terms = SecurityActionTerms.of(action, splitsOf(action.getSecurityOld()));
    draft.fromFactor = terms.fromFactor();
    draft.toFactor = terms.toFactor();
    draft.containedInUnits = terms.containedInUnits();
    securityActionService.findPairPrice(action).ifPresentOrElse(price -> {
      draft.oldPrice = price.price();
      draft.newPrice = terms.convertPrice(price.price());
    }, () -> draft.refuse("gt.security.action.no.pair.price"));
    Security successor = action.getSecurityNew();
    quotes.findFirstByIdSecuritycurrencyAndDateBetweenAndCloseGreaterThanOrderByDateAsc(
        successor.getIdSecuritycurrency(), date, end, 0).ifPresent(quote -> draft.newPriceDate = quote.getDate());
    splitsOf(successor).stream()
        .filter(split -> split.getSplitDate().isAfter(date) && terms.isRepeatedBySuccessorSplit(action, split))
        .findFirst().ifPresent(split -> draft.refuse("gt.simulation.action.split.repeated", successor.getName(),
            split.getSplitDate()));
  }

  private void spinOff(Draft draft, LocalDate end) {
    SecurityAction action = draft.action;
    LocalDate date = action.getActionDate();
    Security parent = action.getSecurityOld();
    Integer parentId = parent.getIdSecuritycurrency();
    draft.historyConvertible = action.getHistoryBasis() == SpinOffHistoryBasis.ADJUSTED
        || action.getHistoryBasis() == SpinOffHistoryBasis.UNADJUSTED;
    draft.attempt(() -> parentRefresh.requireNotPending(parentId));
    draft.attempt(() -> SpinOffActionService.requireLaterHistoryDetermined(actions, parentId,
        deliveredBy(action).map(Security::getIdSecuritycurrency).toList(), date));
    draft.attempt(() -> draft.oldPrice = SpinOffApplyService.parentClose(quotes, parentId, splitsOf(parent), date));
    for (SecurityActionAllotment allotment : action.getAllotments()) {
      Security child = allotment.getSecurityNew();
      Integer childId = child.getIdSecuritycurrency();
      SpinOffApplyService.DatedClose[] close = new SpinOffApplyService.DatedClose[1];
      draft.attempt(() -> close[0] = SpinOffApplyService.childClose(quotes, child, splitsOf(child), date));
      draft.allotments.add(new ReplayAllotment(childId, child.getCurrency(), allotment.getFromFactor(),
          allotment.getToFactor(), close[0] == null ? null : close[0].close(),
          close[0] == null ? null : close[0].date()));
      if (close[0] != null) {
        draft.requirePriced(child, close[0].date(), end);
        draft.attempt(() -> rate(draft, child.getCurrency(), parent.getCurrency(), close[0].date()));
      }
    }
  }

  private void merger(Draft draft, LocalDate end) {
    SecurityAction action = draft.action;
    LocalDate date = action.getActionDate();
    Integer oldId = action.getSecurityOld().getIdSecuritycurrency();
    draft.fromFactor = action.getFromFactor();
    draft.toFactor = action.getToFactor();
    draft.attempt(() -> SpinOffActionService.requireLaterHistoryDetermined(actions, oldId,
        deliveredBy(action).map(Security::getIdSecuritycurrency).toList(), date));
    Security successor = action.getSecurityNew();
    if (successor != null) {
      draft.attempt(() -> {
        var price = MergerApplyService.successorPrice(quotes, successor, splitsOf(successor), date);
        draft.newPrice = price.close();
        draft.newPriceDate = price.date();
        draft.requirePriced(successor, price.date(), end);
      });
      draft.attempt(() -> rate(draft, successor.getCurrency(), action.getSecurityOld().getCurrency(), date));
    }
  }

  /**
   * Adds the conversions into the currencies of the settlement accounts, one account per portfolio as when a client
   * applies the action. An ISIN change is booked at one value on both sides and needs only the rate of the old
   * security.
   */
  private void settlementRates(Draft draft, Set<Integer> portfolios) {
    SecurityAction action = draft.action;
    String oldCurrency = action.getSecurityOld().getCurrency();
    Set<String> settlement = new LinkedHashSet<>();
    portfolios.forEach(
        portfolio -> settlement.add(support.preferredCashaccount(portfolio, oldCurrency).getCurrency()));
    Set<String> converted = new LinkedHashSet<>(List.of(oldCurrency));
    if (action.getActionType() != SecurityActionType.ISIN_CHANGE) {
      deliveredBy(action).forEach(security -> converted.add(security.getCurrency()));
    }
    for (String from : converted) {
      settlement.forEach(to -> rate(draft, from, to, action.getActionDate()));
    }
  }

  private void rate(Draft draft, String from, String to, LocalDate date) {
    var rate = support.exchangeRate(from, to, date);
    draft.rates.add(new ReplayRate(from, to, date, rate.pairId(), rate.multiplier()));
  }

  private List<Securitysplit> splitsOf(Security security) {
    return splits.findByIdSecuritycurrencyOrderBySplitDateAsc(security.getIdSecuritycurrency());
  }

  /** An action while its values are collected. The first reason against its booking is kept, prices found later too. */
  private static final class Draft {
    private final SecurityAction action;
    private Integer fromFactor;
    private Integer toFactor;
    private boolean containedInUnits;
    private Double oldPrice;
    private Double newPrice;
    private LocalDate newPriceDate;
    private boolean historyConvertible = true;
    private ReplayReason unavailable;
    private final List<ReplayAllotment> allotments = new ArrayList<>();
    private final Set<ReplayRate> rates = new LinkedHashSet<>();

    private Draft(SecurityAction action) {
      this.action = action;
    }

    private void refuse(String key, Object... arguments) {
      if (unavailable == null) {
        unavailable = new ReplayReason(key, Stream.of(arguments).map(Objects::toString).toList());
      }
    }

    /** Turns the refusal of a rule shared with the apply services into the reason of this action. */
    private void attempt(Runnable rule) {
      try {
        rule.run();
      } catch (DataViolationException e) {
        Consumer<DataViolation> toReason = violation -> refuse(violation.getMessageKey(),
            violation.getData() == null ? new Object[0] : violation.getData());
        e.getDataViolation().stream().findFirst().ifPresent(toReason);
      }
    }

    /** A price known only after the end of the run would be a look ahead. */
    private void requirePriced(Security security, LocalDate priceDate, LocalDate end) {
      if (priceDate.isAfter(end)) {
        refuse("gt.simulation.action.price.after.end", security.getName(), priceDate);
      }
    }

    private ReplayAction freeze() {
      Security successor = action.getSecurityNew();
      return new ReplayAction(action.getIdSecurityAction(), action.getActionType(), action.getActionDate(),
          action.getSecurityOld().getIdSecuritycurrency(),
          successor == null ? null : successor.getIdSecuritycurrency(), fromFactor, toFactor, containedInUnits,
          action.getFractionPrice(), action.getCashAmount(), oldPrice, newPrice, newPriceDate, List.copyOf(allotments),
          List.copyOf(rates), historyConvertible, unavailable);
    }
  }
}
