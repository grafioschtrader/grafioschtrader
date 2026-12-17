package grafioschtrader.ppimport;

import static grafioschtrader.types.TransactionType.*;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.ppimport.PpClientData.PpBooking;
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;
import grafioschtrader.reportviews.securityaccount.CostLedger;
import grafioschtrader.reportviews.securityaccount.CostLot;
import grafioschtrader.types.CostBasisMethod;
import grafioschtrader.types.PpBondDenomination;
import grafioschtrader.types.PpSplitBasis;
import grafioschtrader.types.TransactionType;

/** Plans in today's share basis internally. Only the emitted legs use the units booked on the transaction date. */
final class PpImportPlanner {
  /**
   * Directed exchange rate.
   *
   * @param from source currency
   * @param to   target currency
   */
  record Pair(String from, String to) {
  }

  /**
   * Lookup key for a historical close.
   *
   * @param pair currency direction
   * @param date booking day
   */
  record Rate(Pair pair, LocalDate date) {
  }

  /**
   * GT data used to replay the complete file without repository calls.
   *
   * @param method    tenant cost basis default
   * @param precision fraction digits by currency
   * @param splits    split history by PP security UUID
   * @param closes    historical exchange rates
   */
  record Market(CostBasisMethod method, Map<String, Integer> precision, Map<String, List<Securitysplit>> splits,
      Map<Rate, Double> closes) {
    /**
     * Resolve precision for cash rounding.
     *
     * @param currency monetary currency
     * @return configured digits or the GT default
     */
    int digits(String currency) {
      return precision.getOrDefault(currency, BaseConstants.FID_STANDARD_FRACTION_DIGITS);
    }
  }

  /**
   * One GT transaction generated from a PP operation.
   *
   * @param type      GT transaction type
   * @param account   cash account UUID
   * @param depot     custody account UUID or null
   * @param amount    signed cash delta
   * @param units     GT quantity
   * @param quotation gross price per unit
   * @param fee       fee in quote currency
   * @param tax       tax in quote currency
   * @param pair      currency conversion or null
   * @param rate      exchange rate or null
   * @param funding   deposit generated solely to cover a shortfall
   */
  record Leg(TransactionType type, String account, String depot, double amount, double units, double quotation,
      double fee, double tax, Pair pair, Double rate, boolean funding) {
    Leg(TransactionType type, String account, String depot, double amount, double units, double quotation, double fee,
        double tax, Pair pair, Double rate) {
      this(type, account, depot, amount, units, quotation, fee, tax, pair, rate, false);
    }
  }

  /**
   * Preserves the source identity of a multi-row transaction.
   *
   * @param source linked PP operation
   * @param legs   GT transactions in posting order
   */
  record PpPlannedBooking(PpBooking source, List<Leg> legs) {
  }

  /**
   * Holding shared by all source instruments mapped to one security in a depot.
   *
   * @param depot    source custody account UUID
   * @param security GT security id
   */
  record Position(String depot, Integer security) {
  }

  final PpCashCompletion completion;
  private final PpLayout layout;
  private final Market market;
  private final Map<String, String> currencies = new HashMap<>();
  private final Map<Position, Holding> holdings = new HashMap<>();
  /** Final balance by source cash account. */
  final Map<String, Double> balances = new HashMap<>();
  /** Accounts requiring overdraft privileges at any point in the replay. */
  final Set<String> overdraft = new HashSet<>();
  /** Last posting date by source account or depot. */
  final Map<String, LocalDate> last = new HashMap<>();
  /** Validated transactions in persistence order. */
  final List<PpPlannedBooking> operations = new ArrayList<>();
  /** Transfers rescheduled to a covering purchase on the same day. */
  final Set<String> deferredTransfers = new HashSet<>();

  private PpImportPlanner(PpClientData data, PpLayout layout, Market market) {
    this.layout = layout;
    this.market = market;
    completion = data.fundCash() ? new PpCashCompletion(data, balances, layout.cash, market::digits) : null;
    data.instruments().forEach(s -> currencies.put(s.id(), s.currency()));
  }

  /**
   * Replay bookings in posting order and calculate balances, positions and transaction legs.
   *
   * @param data   normalized source snapshot
   * @param layout validated mapping
   * @param market rates, precision and split history
   * @return replay state ready for validation and persistence
   * @throws grafiosch.exceptions.DataViolationException for inconsistent holdings, rates or quantities
   */
  static PpImportPlanner plan(PpClientData data, PpLayout layout, Market market) {
    var planner = new PpImportPlanner(data, layout, market);
    var ordered = PpLedger.ordered(data);
    Map<String, List<PpBooking>> afterPurchase = new HashMap<>();
    for (int i = 0; i < ordered.size(); i++) {
      var b = ordered.get(i);
      if (planner.completion != null)
        planner.completion.before(b.date(), planner::correct);
      var purchase = planner.coveringPurchase(ordered, i);
      if (purchase != null) {
        afterPurchase.computeIfAbsent(purchase.id(), _ -> new ArrayList<>()).add(b);
        continue;
      }
      planner.append(b);
      for (var transfer : afterPurchase.getOrDefault(b.id(), List.of())) {
        planner.deferredTransfers.add(transfer.id());
        planner.append(
            new PpBooking(transfer.id(), transfer.kind(), transfer.account(), transfer.depot(), transfer.otherAccount(),
                transfer.otherDepot(), b.time(), transfer.exDate(), transfer.currency(), transfer.amount(),
                transfer.shares(), transfer.note(), transfer.instrument(), transfer.units(), transfer.targetAmount()));
      }
    }
    if (planner.completion != null)
      planner.completion.before(null, planner::correct);
    return planner;
  }

  private void append(PpBooking booking) {
    List<Leg> result = new ArrayList<>();
    for (var leg : legs(booking)) {
      if (completion != null) {
        double amount = completion.funding(leg.account(), leg.amount());
        if (amount > 0) {
          var deposit = new Leg(DEPOSIT, leg.account(), null, amount, 0, 0, 0, 0, null, null, true);
          result.add(deposit);
          record(booking, deposit);
        }
      }
      result.add(leg);
      record(booking, leg);
    }
    operations.add(new PpPlannedBooking(booking, result));
  }

  private void correct(PpBooking booking) {
    var correction = legs(booking);
    operations.add(new PpPlannedBooking(booking, correction));
    correction.forEach(l -> record(booking, l));
  }

  /**
   * PP issue 4446 has a date-only transfer from an empty depot before the matching timed purchase. GT orders by
   * timestamp, then purchase before reduction. Never borrow units from a later date.
   */
  private PpBooking coveringPurchase(List<PpBooking> ordered, int index) {
    var b = ordered.get(index);
    if (b.kind() != Kind.SECURITY_TRANSFER || !LocalTime.MIDNIGHT.equals(b.time().toLocalTime())
        || holding(b, b.depot()).units != 0) {
      return null;
    }
    for (int i = index + 1; i < ordered.size(); i++) {
      var next = ordered.get(i);
      if (!next.date().equals(b.date())) {
        break;
      }
      if (next.depot().equals(b.depot()) && next.instrument().equals(b.instrument())) {
        return next.kind() == Kind.PURCHASE && next.shares() >= b.shares() ? next : null;
      }
    }
    return null;
  }

  private void record(PpBooking b, Leg leg) {
    last.put(leg.account(), b.date());
    if (leg.depot() != null) {
      last.put(leg.depot(), b.date());
    }
    double balance = round(leg.account(), balances.getOrDefault(leg.account(), 0d) + leg.amount());
    balances.put(leg.account(), balance);
    if (balance < 0) {
      overdraft.add(leg.account());
    }
  }

  private List<Leg> legs(PpBooking b) {
    return switch (b.kind()) {
    case CASH_TRANSFER -> cashTransfer(b);
    case PURCHASE, SALE, INBOUND_DELIVERY, OUTBOUND_DELIVERY, DIVIDEND -> trade(b);
    case SECURITY_TRANSFER -> transfer(b);
    case DEPOSIT -> List.of(cash(DEPOSIT, b.account(), b.amount()));
    case REMOVAL -> List.of(cash(WITHDRAWAL, b.account(), -b.amount()));
    case INTEREST, INTEREST_CHARGE -> List.of(new Leg(INTEREST_CASHACCOUNT, b.account(), null,
        round(b.account(), b.kind() == Kind.INTEREST ? b.amount() : -b.amount()), 0, 0, 0, tax(b), null, null));
    case FEE, FEE_REFUND, TAX, TAX_REFUND -> List.of(new Leg(FEE, b.account(), b.depot().isBlank() ? null : b.depot(),
        round(b.account(), b.kind() == Kind.FEE || b.kind() == Kind.TAX ? -b.amount() : b.amount()), 0, 0, 0, 0, null,
        null));
    default -> throw PpFileReader.invalid("unknown.format");
    };
  }

  private Leg cash(TransactionType type, String account, double amount) {
    return new Leg(type, account, null, round(account, amount), 0, 0, 0, 0, null, null);
  }

  private double round(String account, double amount) {
    return DataHelper.round(amount, market.digits(layout.cash.get(account)));
  }

  private List<Leg> cashTransfer(PpBooking b) {
    String from = layout.cash.get(b.account());
    String to = layout.cash.get(b.otherAccount());
    PpLayout.require(to != null && !b.account().equals(b.otherAccount()));
    double net = b.amount() - b.fees();
    double deposit = b.targetAmount() != null ? b.targetAmount()
        : from.equals(to) ? net : b.gross() == null ? 0 : b.gross().fxAmount();
    deposit = round(b.otherAccount(), deposit);
    Pair pair = from.equals(to) ? null : new Pair(from, to);
    Double rate = pair == null ? null : DataHelper.round(deposit / net, BaseConstants.FID_MAX_FRACTION_DIGITS);
    if (net <= 0 || deposit <= 0 || rate != null && rate <= 0
        || round(b.account(), -deposit / (rate == null ? 1 : rate) - b.fees()) != round(b.account(), -b.amount())) {
      throw PpFileReader.invalid("transfer");
    }
    return List.of(new Leg(WITHDRAWAL, b.account(), null, -b.amount(), 0, 0, b.fees(), 0, pair, rate),
        new Leg(DEPOSIT, b.otherAccount(), null, deposit, 0, 0, 0, 0, pair, rate));
  }

  private double tax(PpBooking b) {
    return b.units().stream().filter(u -> u.kind() == PpClientData.Unit.Kind.TAX).mapToDouble(u -> u.amount()).sum();
  }

  private double factor(PpBooking b) {
    return Securitysplit.calcSplitFatorForFromDate(market.splits().get(b.instrument()), b.date());
  }

  private double units(PpBooking b) {
    var choice = layout.selections.get(b.instrument());
    double shares = choice.bond() == PpBondDenomination.NOMINAL ? b.shares() / 100 : b.shares();
    return choice.split() == PpSplitBasis.ADJUSTED ? shares / factor(b) : shares;
  }

  private List<Leg> trade(PpBooking b) {
    boolean delivery = b.kind() == Kind.INBOUND_DELIVERY || b.kind() == Kind.OUTBOUND_DELIVERY;
    boolean buy = b.kind() == Kind.PURCHASE || b.kind() == Kind.INBOUND_DELIVERY;
    boolean dividend = b.kind() == Kind.DIVIDEND;
    String account = delivery && b.account().isBlank() ? layout.settlement.get(b.depot()) : b.account();
    String depot = dividend ? dividendDepot(b) : b.depot();
    var holding = holding(b, depot);
    double units = units(b);
    if (dividend && units == 0) {
      units = holding.at(b.exDate() == null ? b.date() : b.exDate()) / factor(b);
      if (units == 0) {
        units = holding.at(b.date()) / factor(b);
      }
    }
    if (units <= 0) {
      throw PpFileReader.invalid("units");
    }
    String currency = currencies.get(b.instrument());
    double gross = b.grossValue(currency);
    if (gross <= 0) {
      throw PpFileReader.invalid("quotation");
    }
    Pair pair = pair(currency, account);
    double rate = rate(b, pair, delivery);
    double conversion = b.currency().equals(currency) ? 1 : rate(b, new Pair(currency, b.currency()), false);
    double tax = tax(b) / conversion;
    double fee = b.fees() / conversion;
    double amount = delivery ? (buy ? -gross - fee - tax : gross - fee - tax) * rate : buy ? -b.amount() : b.amount();
    var leg = new Leg(dividend ? DIVIDEND : buy ? ACCUMULATE : REDUCE, account, depot, round(account, amount), units,
        gross / units, fee, tax, pair, pair == null ? null : rate);
    if (buy) {
      holding.add(b, units * factor(b), gross + fee + tax);
    } else if (!dividend) {
      holding.reduce(b, units * factor(b));
    }
    if (!delivery) {
      return List.of(leg);
    }
    Leg offset = cash(buy ? DEPOSIT : WITHDRAWAL, account, -leg.amount());
    return buy ? List.of(offset, leg) : List.of(leg, offset);
  }

  private Pair pair(String currency, String account) {
    String target = layout.cash.get(account);
    return currency.equals(target) ? null : new Pair(currency, target);
  }

  private double rate(PpBooking b, Pair pair, boolean allowMarket) {
    if (pair == null) {
      return 1;
    }
    var gross = b.gross();
    if (b.kind() != Kind.SECURITY_TRANSFER && gross != null && gross.currency().equals(pair.to())
        && gross.fx().equals(pair.from()) && gross.fxAmount() > 0 && gross.amount() > 0) {
      return completion != null && gross.rate() > 0 ? gross.rate() : gross.amount() / gross.fxAmount();
    }
    Double close = market.closes().get(new Rate(pair, b.date()));
    if (!allowMarket || close == null || close <= 0) {
      throw PpFileReader.invalid("currencypair.no.rate");
    }
    return close;
  }

  private List<Leg> transfer(PpBooking b) {
    double units = units(b);
    double today = units * factor(b);
    double cost = holding(b, b.depot()).reduce(b, today);
    if (cost <= 0) {
      throw PpFileReader.invalid("quotation");
    }
    holding(b, b.otherDepot()).add(b, today, cost);
    Leg sale = transferLeg(b, b.depot(), REDUCE, cost, units);
    Leg buy = transferLeg(b, b.otherDepot(), ACCUMULATE, cost, units);
    Leg out = cash(WITHDRAWAL, sale.account(), -sale.amount());
    Leg in = cash(DEPOSIT, buy.account(), -buy.amount());
    return sale.account().equals(buy.account()) ? List.of(sale, in, out, buy) : List.of(sale, out, in, buy);
  }

  private Leg transferLeg(PpBooking b, String depot, TransactionType type, double cost, double units) {
    String account = layout.settlement.get(depot);
    Pair pair = pair(currencies.get(b.instrument()), account);
    double rate = rate(b, pair, true);
    return new Leg(type, account, depot, round(account, (type == REDUCE ? cost : -cost) * rate), units, cost / units, 0,
        0, pair, pair == null ? null : rate);
  }

  private String dividendDepot(PpBooking b) {
    if (!b.depot().isBlank() && layout.owners.get(b.depot()) == layout.owners.get(b.account())
        && holding(b, b.depot()).at(b.exDate() == null ? b.date() : b.exDate()) > 0)
      return b.depot();
    String selected = null;
    double largest = 0;
    for (var depot : layout.depots.keySet().stream().sorted().toList()) {
      if (layout.owners.get(depot) != layout.owners.get(b.account())) {
        continue;
      }
      double units = holding(b, depot).at(b.exDate() == null ? b.date() : b.exDate());
      if (units > largest || selected == null && b.account().equals(layout.settlement.get(depot))) {
        selected = depot;
        largest = units;
      }
    }
    if (selected == null) {
      throw PpFileReader.invalid("dividend.no.securityaccount");
    }
    return selected;
  }

  private Holding holding(PpBooking b, String depot) {
    var position = new Position(depot, layout.selections.get(b.instrument()).idSecuritycurrency());
    return holdings.computeIfAbsent(position, _ -> {
      var method = layout.owners.get(depot).method();
      return new Holding(method == null ? market.method() : method);
    });
  }

  /**
   * Estimate transaction capacity before resolving rates. Each delivery has a balancing cash leg and a security
   * transfer is a pair of deliveries. The locked recheck counts the actual planned legs.
   *
   * @param kind linked PP operation
   * @return number of resulting GT transaction rows
   */
  static int legCount(Kind kind) {
    return switch (kind) {
    case INBOUND_DELIVERY, OUTBOUND_DELIVERY, CASH_TRANSFER -> 2;
    case SECURITY_TRANSFER -> 4;
    default -> 1;
    };
  }

  /**
   * Check remaining positions across depots.
   *
   * @param security GT security id
   * @return whether any units remain after replay
   */
  boolean open(Integer security) {
    return holdings.entrySet().stream().anyMatch(e -> e.getKey().security().equals(security) && e.getValue().units > 0);
  }

  /** FIFO and LIFO share GT's lot consumption rules. Average cost uses a single pool per depot. */
  private static final class Holding {
    private final TreeMap<LocalDate, Double> history = new TreeMap<>();
    private final CostBasisMethod method;
    private final CostLedger lots = new CostLedger();
    private double units;
    private double cost;

    private Holding(CostBasisMethod method) {
      this.method = method == null ? CostBasisMethod.AVERAGE_COST : method;
    }

    private double at(LocalDate date) {
      var value = history.floorEntry(date);
      return value == null ? 0 : value.getValue();
    }

    private void add(PpBooking b, double amount, double purchase) {
      if (method != CostBasisMethod.AVERAGE_COST) {
        lots.add(new CostLot(null, b.time(), null, amount, purchase));
      }
      units += amount;
      cost += purchase;
      history.put(b.date(), units);
    }

    private double reduce(PpBooking b, double amount) {
      if (amount <= 0 || units <= 0 || DataHelper.round(units - amount, 8) < 0) {
        throw PpFileReader.invalid("holding");
      }
      double sold = method == CostBasisMethod.AVERAGE_COST ? cost * amount / units : lots.reduce(amount, method).cost();
      units = DataHelper.round(units - amount, 8);
      cost = units == 0 ? 0 : cost - sold;
      history.put(b.date(), units);
      return sold;
    }
  }
}
