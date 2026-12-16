package grafioschtrader.ppimport;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToIntFunction;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafioschtrader.GlobalConstants;
import grafioschtrader.dto.PpAnalysisResult.BookingCount;
import grafioschtrader.ppimport.PpClientData.PpBooking;
import grafioschtrader.ppimport.PpWire.Entry.Kind;

/** Cash and date checks for the proposed structure, before any user choices or GT transactions exist. */
final class PpLedger {
  private static final LocalDate EARLIEST = LocalDate.parse(GlobalConstants.OLDEST_TRADING_DAY);
  private static final List<Kind> ORDER = List.of(Kind.DEPOSIT, Kind.CASH_TRANSFER, Kind.INBOUND_DELIVERY,
      Kind.PURCHASE, Kind.DIVIDEND, Kind.INTEREST, Kind.SALE, Kind.OUTBOUND_DELIVERY, Kind.SECURITY_TRANSFER,
      Kind.FEE, Kind.FEE_REFUND, Kind.TAX, Kind.TAX_REFUND, Kind.INTEREST_CHARGE, Kind.REMOVAL);

  interface Diagnostic {
    void report(boolean error, String source, String key);
  }

  final Map<String, String> currencies = new HashMap<>();
  final Map<String, String> references = new HashMap<>();
  final Map<String, Double> balances = new HashMap<>();
  final Set<String> negative = new HashSet<>();
  final Set<String> used = new HashSet<>();
  final Set<String> pairs = new java.util.TreeSet<>();
  final Map<String, List<PpBooking>> byInstrument = new HashMap<>();
  private final Map<Kind, Integer> counts = new EnumMap<>(Kind.class);
  private final Diagnostic diagnostic;
  private final ToIntFunction<String> precision;
  private final Map<String, String> instruments = new HashMap<>();
  int rows;

  PpLedger(PpClientData data, String tenantCurrency, LocalDate closed, Set<LocalDate> tradingDays,
      ToIntFunction<String> precision, Diagnostic diagnostic) {
    this.diagnostic = diagnostic;
    this.precision = precision;
    data.accounts().forEach(a -> {
      currencies.put(a.id(), a.currency());
      pair(data.baseCurrency(), a.currency());
      pair(a.currency(), data.baseCurrency());
      pair(a.currency(), tenantCurrency);
    });
    data.depots().forEach(d -> references.put(d.id(), d.reference()));
    data.instruments().forEach(s -> instruments.put(s.id(), s.currency()));
    var ordered = data.bookings().stream().sorted(Comparator.comparing(PpBooking::time)
        .thenComparingInt(b -> ORDER.indexOf(b.kind()))).toList();
    for (var b : ordered) {
      dates(b, closed, tradingDays);
      apply(b);
    }
    byInstrument.keySet().forEach(id -> {
      pair(instruments.get(id), data.baseCurrency());
      pair(instruments.get(id), tenantCurrency);
    });
  }

  private void dates(PpBooking b, LocalDate closed, Set<LocalDate> tradingDays) {
    if (b.date().isBefore(EARLIEST)) {
      issue(b, true, "early");
    }
    if (b.kind() == Kind.DIVIDEND && b.exDate() != null && b.exDate().isBefore(EARLIEST)) {
      issue(b, true, "exdate");
    }
    if (closed != null && !b.date().isAfter(closed)) {
      issue(b, true, "closed");
    }
    if (switch (b.kind()) {
      case PURCHASE, SALE, DIVIDEND, INBOUND_DELIVERY, OUTBOUND_DELIVERY, SECURITY_TRANSFER -> true;
      default -> false;
    } && !tradingDays.contains(b.date())) {
      issue(b, true, "trading");
    }
  }

  private void apply(PpBooking b) {
    counts.merge(b.kind(), 1, Integer::sum);
    rows += switch (b.kind()) {
      case INBOUND_DELIVERY, OUTBOUND_DELIVERY, CASH_TRANSFER -> 2;
      case SECURITY_TRANSFER -> 4;
      default -> 1;
    };
    used.addAll(List.of(b.account(), b.otherAccount(), b.depot(), b.otherDepot()));
    if (!b.instrument().isBlank()) {
      byInstrument.computeIfAbsent(b.instrument(), _ -> new ArrayList<>()).add(b);
      if (!instruments.containsKey(b.instrument())) {
        issue(b, true, "reference");
      }
    }
    switch (b.kind()) {
      case PURCHASE, SALE, DIVIDEND -> {
        security(b, b.account());
        change(b, b.account(), b.kind() == Kind.PURCHASE ? -b.amount() : b.amount());
      }
      case CASH_TRANSFER -> transfer(b);
      case INBOUND_DELIVERY, OUTBOUND_DELIVERY, SECURITY_TRANSFER -> {
        issue(b, false, "neutral");
        security(b, references.get(b.depot()));
        if (b.kind() == Kind.SECURITY_TRANSFER) {
          securityPair(b, references.get(b.otherDepot()));
        }
      }
      default -> {
        if (b.kind() == Kind.TAX || b.kind() == Kind.TAX_REFUND) {
          issue(b, false, "tax");
        }
        if (!b.instrument().isEmpty()) {
          issue(b, false, "lost");
        }
        change(b, b.account(), switch (b.kind()) {
          case REMOVAL, FEE, TAX, INTEREST_CHARGE -> -b.amount();
          default -> b.amount();
        });
      }
    }
  }

  private void security(PpBooking b, String account) {
    securityPair(b, account);
    if (b.instrument().isBlank() || (b.kind() != Kind.DIVIDEND && !references.containsKey(b.depot()))
        || (b.kind() == Kind.SECURITY_TRANSFER && !references.containsKey(b.otherDepot()))) {
      issue(b, true, "reference");
    }
    if (b.kind() != Kind.DIVIDEND && b.shares() == 0) {
      issue(b, true, "units");
    }
    if (b.kind() != Kind.SECURITY_TRANSFER && b.grossValue(instruments.get(b.instrument())) <= 0) {
      issue(b, true, "quotation");
    }
  }

  private void securityPair(PpBooking b, String account) {
    if (account != null && !account.isBlank()) {
      used.add(account);
      pair(instruments.get(b.instrument()), currencies.get(account));
    }
  }

  private void transfer(PpBooking b) {
    String from = currencies.get(b.account());
    String to = currencies.get(b.otherAccount());
    change(b, b.account(), -b.amount());
    if (from == null || to == null) {
      issue(b, true, "reference");
      return;
    }
    pair(from, to);
    double net = b.amount() - b.fees();
    double deposit = b.targetAmount() != null ? b.targetAmount()
        : from.equals(to) ? net : b.gross() != null && to.equals(b.gross().fx()) ? b.gross().fxAmount() : 0;
    deposit = rounded(deposit, to);
    double rate = from.equals(to) ? 1 : DataHelper.round(deposit / net, BaseConstants.FID_MAX_FRACTION_DIGITS);
    if (net <= 0 || deposit <= 0 || rate <= 0
        || rounded(-deposit / rate - b.fees(), from) != rounded(-b.amount(), from)) {
      issue(b, true, "transfer");
    }
    change(b, b.otherAccount(), deposit);
  }

  private void change(PpBooking b, String account, double delta) {
    String currency = currencies.get(account);
    if (currency == null) {
      issue(b, true, "reference");
      return;
    }
    double balance = rounded(balances.getOrDefault(account, 0d) + rounded(delta, currency), currency);
    balances.put(account, balance);
    if (balance < 0) {
      negative.add(account);
    }
  }

  private double rounded(double value, String currency) {
    return DataHelper.round(value, precision.applyAsInt(currency));
  }

  private void issue(PpBooking b, boolean error, String key) {
    diagnostic.report(error, b.date() + " " + b.kind() + " " + b.id(), key);
  }

  private void pair(String from, String to) {
    if (from != null && to != null && !from.isBlank() && !to.isBlank() && !from.equals(to)) {
      pairs.add(from + "/" + to);
    }
  }

  List<BookingCount> counts() {
    return counts.entrySet().stream().map(e -> new BookingCount(e.getKey().name(), e.getValue(), switch (e.getKey()) {
      case PURCHASE -> "ACCUMULATE";
      case SALE -> "REDUCE";
      case REMOVAL -> "WITHDRAWAL";
      case INTEREST, INTEREST_CHARGE -> "INTEREST_CASHACCOUNT";
      case FEE_REFUND, TAX, TAX_REFUND -> "FEE";
      case CASH_TRANSFER -> "CashAccountTransfer";
      case INBOUND_DELIVERY -> "DEPOSIT + ACCUMULATE";
      case OUTBOUND_DELIVERY -> "REDUCE + WITHDRAWAL";
      case SECURITY_TRANSFER -> "REDUCE + WITHDRAWAL, DEPOSIT + ACCUMULATE";
      default -> e.getKey().name();
    })).toList();
  }
}
