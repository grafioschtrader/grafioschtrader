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
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;
import grafioschtrader.types.PpFindingCode;

/** Cash and date checks for the proposed structure, before any user choices or GT transactions exist. */
final class PpLedger {
  private static final LocalDate EARLIEST = LocalDate.parse(GlobalConstants.OLDEST_TRADING_DAY);
  private static final List<Kind> ORDER = List.of(Kind.DEPOSIT, Kind.CASH_TRANSFER, Kind.INBOUND_DELIVERY,
      Kind.PURCHASE, Kind.DIVIDEND, Kind.INTEREST, Kind.SALE, Kind.OUTBOUND_DELIVERY, Kind.SECURITY_TRANSFER, Kind.FEE,
      Kind.FEE_REFUND, Kind.TAX, Kind.TAX_REFUND, Kind.INTEREST_CHARGE, Kind.REMOVAL);

  /** Receives findings and formats source values for the requesting user. */
  interface Diagnostic {
    /**
     * Collect a validation result.
     *
     * @param error  whether the finding blocks import
     * @param source localized source context
     * @param key    category used for translation and later rechecks
     */
    void report(boolean error, String source, PpFindingCode key);

    /**
     * @return locale for rendering dates and counts in the source context
     */
    default java.util.Locale locale() {
      return java.util.Locale.ROOT;
    }

    /**
     * @param day source calendar day
     * @return localized date without a time zone conversion
     */
    default String date(LocalDate day) {
      return java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
          .withLocale(locale()).format(day);
    }

    /**
     * @param count number of source or resulting rows
     * @return localized integer using the user's separators
     */
    default String number(int count) {
      return java.text.NumberFormat.getIntegerInstance(locale()).format(count);
    }
  }

  /** Currency by source cash account. */
  final Map<String, String> currencies = new HashMap<>();
  /** Reference cash account UUID by depot. */
  final Map<String, String> references = new HashMap<>();
  /** Projected cash balances before mapping. */
  final Map<String, Double> balances = new HashMap<>();
  /** Cash accounts with an interim overdraft. */
  final Set<String> negative = new HashSet<>();
  /** Source accounts and depots referenced by bookings. */
  final Set<String> used = new HashSet<>();
  /** Directed currency pairs required by the source. */
  final Set<String> pairs = new java.util.TreeSet<>();
  /** Chronological operations grouped by security UUID. */
  final Map<String, List<PpBooking>> byInstrument = new HashMap<>();
  private final Map<Kind, Integer> counts = new EnumMap<>(Kind.class);
  private final PpClientData data;
  final PpCashCompletion completion;
  final Set<String> openAccounts = new HashSet<>();
  private final Diagnostic diagnostic;
  private final ToIntFunction<String> precision;
  private final Map<String, String> instruments = new HashMap<>();
  /** Estimated number of GT transaction rows. */
  int rows;

  /**
   * Validate dates and project cash movements before the user decides how to merge accounts.
   *
   * @param data           source snapshot
   * @param tenantCurrency tenant reporting currency
   * @param closed         last closed date or null
   * @param tradingDays    GT trading calendar
   * @param precision      currency fraction digits
   * @param diagnostic     destination for validation findings
   */
  PpLedger(PpClientData data, String tenantCurrency, LocalDate closed, Set<LocalDate> tradingDays,
      ToIntFunction<String> precision, Diagnostic diagnostic) {
    this.data = data;
    this.diagnostic = diagnostic;
    completion = data.fundCash() ? new PpCashCompletion(data, balances, currencies, precision) : null;
    this.precision = precision;
    data.accounts().forEach(a -> {
      currencies.put(a.id(), a.currency());
      pair(data.baseCurrency(), a.currency());
      pair(a.currency(), data.baseCurrency());
      pair(a.currency(), tenantCurrency);
    });
    data.depots().forEach(d -> references.put(d.id(), d.reference()));
    data.instruments().forEach(s -> {
      if (s.id().isBlank() || instruments.put(s.id(), s.currency()) != null) {
        throw PpFileReader.invalid("unknown.format");
      }
    });
    for (var balance : data.balances()) {
      if (balance.date().isBefore(EARLIEST))
        diagnostic.report(true, balance.account() + " " + diagnostic.date(balance.date()), PpFindingCode.EARLY);
      if (closed != null && !balance.date().isAfter(closed))
        diagnostic.report(true, balance.account() + " " + diagnostic.date(balance.date()), PpFindingCode.CLOSED);
    }
    for (var b : ordered(data)) {
      if (completion != null)
        completion.before(b.date(), this::correct);
      if (data.pending().contains(b.id())) {
        openAccounts.add(b.account().isBlank() ? references.get(b.depot()) : b.account());
        issue(b, false, PpFindingCode.RATE_OPEN);
      }
      dates(b, closed, tradingDays);
      apply(b);
    }
    if (completion != null)
      completion.before(null, this::correct);
    byInstrument.keySet().forEach(id -> {
      pair(instruments.get(id), data.baseCurrency());
      pair(instruments.get(id), tenantCurrency);
    });
  }

  /**
   * Sort linked operations by timestamp and posting priority.
   *
   * @param data normalized source file
   * @return stable execution sequence
   */
  static List<PpBooking> ordered(PpClientData data) {
    return data.bookings().stream()
        .sorted(Comparator.comparing(PpBooking::time).thenComparingInt(b -> ORDER.indexOf(b.kind()))).toList();
  }

  private void dates(PpBooking b, LocalDate closed, Set<LocalDate> tradingDays) {
    if (b.date().isBefore(EARLIEST)) {
      issue(b, true, PpFindingCode.EARLY);
    }
    if (b.kind() == Kind.DIVIDEND && b.exDate() != null && b.exDate().isBefore(EARLIEST)) {
      issue(b, true, PpFindingCode.EXDATE);
    }
    if (closed != null && !b.date().isAfter(closed)) {
      issue(b, true, PpFindingCode.CLOSED);
    }
    if (switch (b.kind()) {
    case PURCHASE, SALE, DIVIDEND, INBOUND_DELIVERY, OUTBOUND_DELIVERY, SECURITY_TRANSFER -> true;
    default -> false;
    } && !tradingDays.contains(b.date())) {
      issue(b, true, PpFindingCode.TRADING);
    }
  }

  private void apply(PpBooking b) {
    counts.merge(b.kind(), 1, Integer::sum);
    rows += PpImportPlanner.legCount(b.kind());
    used.addAll(List.of(b.account(), b.otherAccount(), b.depot(), b.otherDepot()));
    if (!b.instrument().isBlank()) {
      byInstrument.computeIfAbsent(b.instrument(), _ -> new ArrayList<>()).add(b);
      if (!instruments.containsKey(b.instrument())) {
        issue(b, true, PpFindingCode.REFERENCE);
      }
    }
    switch (b.kind()) {
    case PURCHASE, SALE, DIVIDEND -> {
      security(b, b.account());
      change(b, b.account(), b.kind() == Kind.PURCHASE ? -b.amount() : b.amount());
    }
    case CASH_TRANSFER -> transfer(b);
    case INBOUND_DELIVERY, OUTBOUND_DELIVERY, SECURITY_TRANSFER -> {
      issue(b, false, PpFindingCode.NEUTRAL);
      security(b, b.account().isBlank() ? references.get(b.depot()) : b.account());
      if (b.kind() == Kind.SECURITY_TRANSFER) {
        securityPair(b, references.get(b.otherDepot()));
      }
    }
    default -> {
      if (b.kind() == Kind.TAX || b.kind() == Kind.TAX_REFUND) {
        issue(b, false, PpFindingCode.TAX);
      }
      if (!b.instrument().isEmpty()) {
        issue(b, false, PpFindingCode.LOST);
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
      issue(b, true, PpFindingCode.REFERENCE);
    }
    if (b.kind() != Kind.DIVIDEND && b.shares() == 0) {
      issue(b, true, PpFindingCode.UNITS);
    }
    if (b.kind() != Kind.SECURITY_TRANSFER && !data.pending().contains(b.id())
        && b.grossValue(data.fundCash() && b.gross() == null ? b.currency() : instruments.get(b.instrument())) <= 0) {
      issue(b, true, PpFindingCode.QUOTATION);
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
      issue(b, true, PpFindingCode.REFERENCE);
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
      issue(b, true, PpFindingCode.TRANSFER);
    }
    change(b, b.otherAccount(), deposit);
  }

  private void change(PpBooking b, String account, double delta) {
    String currency = currencies.get(account);
    if (currency == null) {
      issue(b, true, PpFindingCode.REFERENCE);
      return;
    }
    if (openAccounts.contains(account))
      return;
    delta = rounded(delta, currency);
    if (completion != null) {
      double funding = completion.funding(account, delta);
      if (funding > 0) {
        rows++;
        delta += funding;
      }
    }
    update(account, delta);
  }

  private void correct(PpBooking b) {
    if (!openAccounts.contains(b.account())) {
      rows++;
      update(b.account(), b.kind() == Kind.DEPOSIT ? b.amount() : -b.amount());
    }
  }

  private void update(String account, double delta) {
    double balance = rounded(balances.getOrDefault(account, 0d) + delta, currencies.get(account));
    balances.put(account, balance);
    if (balance < 0) {
      negative.add(account);
    }
  }

  private double rounded(double value, String currency) {
    return DataHelper.round(value, precision.applyAsInt(currency));
  }

  private void issue(PpBooking b, boolean error, PpFindingCode key) {
    diagnostic.report(error, diagnostic.date(b.date()) + " " + data.sourceType(b) + " " + b.id(), key);
  }

  private void pair(String from, String to) {
    if (from != null && to != null && !from.isBlank() && !to.isBlank() && !from.equals(to)) {
      pairs.add(from + "/" + to);
    }
  }

  /**
   * Summarize the transactions by PP kind.
   *
   * @return source counts and corresponding GT operation types
   */
  List<BookingCount> counts() {
    return counts.entrySet().stream()
        .map(e -> new BookingCount(data.sourceTypes().getOrDefault(e.getKey(), e.getKey().name()), e.getValue(),
            switch (e.getKey()) {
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
            }))
        .toList();
  }
}
