package grafioschtrader.platform.degiro;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;

import grafioschtrader.common.MinorCurrencyUnit;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.csv.CsvBookingKind;
import grafioschtrader.platformimport.csv.TemplateConfigurationAndStateCsv;
import grafioschtrader.types.ImportKnownOtherFlags;
import grafioschtrader.types.TransactionType;
import grafioschtrader.validation.ISINValidator;

/**
 * Combines the lines of a DEGIRO account statement to transactions. A purchase in a foreign currency, for example,
 * consists of the trade, two lines of the currency exchange and one or more fees.
 *
 * <p>
 * Every line ends up in exactly one booking, and the effect of every booking on the cash account equals the sum of its
 * lines. What does not fit a rule is reported to the user instead of being guessed.
 * </p>
 */
final class DegiroAccountEvaluator {

  private static final String ORDER_FAILED = "gt.import.degiro.order";
  private static final String COUNTERPART_MISSING = "gt.import.degiro.counterpart";

  private static final int MAX_LENGTH_PRODUCT = 80;
  private static final double CENT_EPSILON = 1e-6;

  /** First number is the quantity, the last one before currency and ISIN the price; the words between do not matter. */
  private static final Pattern TRADE_TEXT = Pattern.compile("^\\D*(" + DegiroNumbers.NUMBER + ")\\s.*?("
      + DegiroNumbers.NUMBER + ")\\s+([A-Za-z]{3})\\s*\\(([^)]*)\\)\\s*$");

  private static final Comparator<DegiroAccountRow> OLDEST_FIRST = Comparator.comparingInt(DegiroAccountRow::line)
      .reversed();

  private final TemplateConfigurationAndStateCsv template;
  private final DegiroNumbers numbers;
  private final List<DegiroBooking> bookings = new ArrayList<>();
  /** Lines that belong to no order. */
  private final List<DegiroAccountRow> unordered = new ArrayList<>();

  private DegiroAccountEvaluator(TemplateConfigurationAndStateCsv template, DegiroNumbers numbers) {
    this.template = template;
    this.numbers = numbers;
  }

  /**
   * Evaluates a statement.
   *
   * @param statement the checked lines
   * @param template  template with the kinds of booking
   * @return all bookings, oldest first
   */
  static List<DegiroBooking> evaluate(DegiroStatement statement, TemplateConfigurationAndStateCsv template) {
    DegiroAccountEvaluator evaluator = new DegiroAccountEvaluator(template, statement.numbers());
    evaluator.evaluateRows(statement.rows());
    statement.unexplained().forEach(row -> evaluator.bookings
        .add(DegiroBooking.failed(null, row, List.of(row), "gt.import.degiro.balance.jump", null)));
    evaluator.bookings.sort(Comparator.comparing((DegiroBooking b) -> b.lead().time())
        .thenComparing(DegiroBooking::lead, OLDEST_FIRST));
    return evaluator.bookings;
  }

  private void evaluateRows(List<DegiroAccountRow> rows) {
    group(rows.stream().filter(r -> !r.order().isEmpty()).toList(), DegiroAccountRow::order).forEach(order -> {
      if (order.stream().anyMatch(DegiroAccountRow::isTrade)) {
        bookings.add(evaluateOrder(order));
      } else {
        unordered.addAll(order);
      }
    });
    rows.stream().filter(r -> r.order().isEmpty()).forEach(unordered::add);
    evaluateTradesWithoutOrder();
    unordered.sort(OLDEST_FIRST);
    Map<CsvBookingKind, List<DegiroAccountRow>> byKind = new HashMap<>();
    unordered.forEach(r -> byKind.computeIfAbsent(r.kind() == CsvBookingKind.TRADE_FEE ? CsvBookingKind.FEE : r.kind(),
        _ -> new ArrayList<>()).add(r));
    byKind.forEach(this::evaluateKind);
    checkComplete(rows);
  }

  private void evaluateKind(CsvBookingKind kind, List<DegiroAccountRow> rows) {
    if (kind == null) {
      rows.forEach(r -> bookings.add(DegiroBooking.failed(r, "gt.import.degiro.unknown.text")));
      return;
    }
    switch (kind) {
    case MANUAL -> rows.forEach(r -> bookings.add(DegiroBooking.failed(r, "gt.import.degiro.manual")));
    case DIVIDEND, DIVIDEND_TAX -> {
      // Evaluated together, whichever of the two kinds comes first
      List<DegiroAccountRow> both = unordered.stream()
          .filter(r -> r.kind() == CsvBookingKind.DIVIDEND || r.kind() == CsvBookingKind.DIVIDEND_TAX).toList();
      if (both.getFirst().kind() == kind) {
        group(both, DegiroAccountEvaluator::dividendKey).forEach(g -> bookings.add(evaluateDividend(g)));
      }
    }
    case CAPITAL_REPAYMENT ->
      group(rows, DegiroAccountEvaluator::dividendKey).forEach(g -> bookings.add(evaluateCapitalRepayment(g)));
    case FEE, INTEREST -> group(rows, r -> List.of(r.time().toLocalDate(), r.currency()))
        .forEach(g -> bookings.add(evaluateDailySum(kind, g)));
    case DEPOSIT, WITHDRAWAL -> rows.forEach(r -> bookings.add(evaluatePayment(r)));
    case FX -> group(rows, r -> List.of(r.time(), r.valueDate())).forEach(this::evaluateExchanges);
    case SWEEP -> group(rows, r -> List.of(r.time(), r.currency())).forEach(this::evaluateSweeps);
    case BUY, SELL, TRADE_FEE -> throw new IllegalStateException("Unexpected booking without order: " + kind);
    }
  }

  private static <K> List<List<DegiroAccountRow>> group(List<DegiroAccountRow> rows,
      Function<DegiroAccountRow, K> key) {
    return List
        .copyOf(rows.stream().collect(Collectors.groupingBy(key, LinkedHashMap::new, Collectors.toList())).values());
  }

  // Purchases and sales
  // ----------------------------------------------------------------------------

  private void evaluateTradesWithoutOrder() {
    List<DegiroAccountRow> trades = unordered.stream().filter(DegiroAccountRow::isTrade).toList();
    Map<DegiroAccountRow, List<DegiroAccountRow>> feesOfTrade = new HashMap<>();
    for (DegiroAccountRow fee : unordered.stream().filter(r -> r.kind() == CsvBookingKind.TRADE_FEE).toList()) {
      List<DegiroAccountRow> matching = trades.stream()
          .filter(t -> !fee.isin().isEmpty() && t.isin().equals(fee.isin()) && t.time().equals(fee.time())
              && t.currency().equals(fee.currency()))
          .toList();
      if (matching.size() == 1) {
        feesOfTrade.computeIfAbsent(matching.getFirst(), _ -> new ArrayList<>()).add(fee);
        unordered.remove(fee);
      }
    }
    unordered.removeAll(trades);
    for (DegiroAccountRow trade : trades) {
      List<DegiroAccountRow> rows = new ArrayList<>(List.of(trade));
      rows.addAll(feesOfTrade.getOrDefault(trade, List.of()));
      bookings.add(evaluateOrder(rows));
    }
  }

  /** One execution of an order. The price is expressed in the trade currency. */
  private record Execution(DegiroAccountRow row, double units, double price) {
  }

  /**
   * Evaluates the lines of one order. A fee in a currency other than the one of the cash account is no part of the
   * trade and is moved to the lines without order.
   */
  private DegiroBooking evaluateOrder(List<DegiroAccountRow> orderRows) {
    List<DegiroAccountRow> trades = orderRows.stream().filter(DegiroAccountRow::isTrade).toList();
    DegiroAccountRow lead = trades.getFirst();
    DegiroBooking failed = DegiroBooking.failed(lead.kind(), lead, orderRows, ORDER_FAILED, lead.text());
    List<DegiroAccountRow> exchange = orderRows.stream().filter(r -> r.kind() == CsvBookingKind.FX).toList();
    List<DegiroAccountRow> fees = orderRows.stream().filter(r -> r.kind() == CsvBookingKind.TRADE_FEE).toList();
    List<Execution> executions = trades.stream().map(this::toExecution).toList();
    if (trades.size() + exchange.size() + fees.size() != orderRows.size() || executions.contains(null)
        || trades.stream().anyMatch(t -> t.kind() != lead.kind() || !t.isin().equals(lead.isin())
            || !t.currency().equals(lead.currency()))) {
      return failed;
    }

    String tradeCurrency = lead.currency();
    long tradeSum = sum(trades);
    long cashSum = tradeSum;
    String cashCurrency = tradeCurrency;
    if (!exchange.isEmpty()) {
      Map<String, Long> sums = exchange.stream().collect(
          Collectors.groupingBy(DegiroAccountRow::currency, Collectors.summingLong(DegiroAccountRow::amount)));
      if (sums.size() != 2 || !sums.containsKey(tradeCurrency) || sums.get(tradeCurrency) == 0
          || Math.abs(sums.get(tradeCurrency) + tradeSum) > 1) {
        return failed;
      }
      cashCurrency = sums.keySet().stream().filter(c -> !c.equals(tradeCurrency)).findFirst().get();
      cashSum = sums.get(cashCurrency);
    }
    String feeCurrency = cashCurrency;
    long feeSum = sum(fees.stream().filter(f -> f.currency().equals(feeCurrency)).toList());
    long total = cashSum + feeSum;
    // A sale whose fees exceed its proceeds cannot be expressed as a sale
    if (Long.signum(cashSum) != Long.signum(tradeSum) || feeSum > 0 || Long.signum(total) != Long.signum(tradeSum)) {
      return failed;
    }
    List<DegiroAccountRow> foreignFees = fees.stream().filter(f -> !f.currency().equals(feeCurrency)).toList();
    unordered.addAll(foreignFees);
    Double rate = exchange.isEmpty() ? null
        : (double) Math.abs(cashSum)
            / Math.abs(sum(exchange.stream().filter(r -> r.currency().equals(tradeCurrency)).toList()));
    List<ImportProperties> properties = executions.stream().map(e -> toTradeProperties(e, feeCurrency)).toList();
    ImportProperties first = properties.getFirst();
    first.setTa(toAmount(Math.abs(total)));
    first.setCex(rate);
    first.setTc1(feeSum == 0 ? null : toAmount(-feeSum) / (rate == null ? 1.0 : rate));
    return DegiroBooking.of(lead.kind(), lead, orderRows.stream().filter(r -> !foreignFees.contains(r)).toList(),
        properties);
  }

  /**
   * Reads quantity and price from the text of a trade.
   *
   * @param row line of a trade
   * @return the execution; null when text, ISIN and amount do not fit together, as for options, whose amount is a
   *         multiple of quantity times price, and for bonds quoted in percent
   */
  private Execution toExecution(DegiroAccountRow row) {
    Matcher matcher = TRADE_TEXT.matcher(row.text());
    if (!matcher.matches() || !isValidIsin(row.isin()) || !matcher.group(4).strip().equals(row.isin())) {
      return null;
    }
    try {
      double units = numbers.number(matcher.group(1));
      double price = numbers.number(matcher.group(2));
      String priceCurrency = matcher.group(3);
      if (MinorCurrencyUnit.isMinorUnit(priceCurrency)) {
        price /= MinorCurrencyUnit.MINOR_TO_MAJOR_DIVIDER;
        priceCurrency = MinorCurrencyUnit.getMajorCurrency(priceCurrency);
      }
      int expectedSign = row.kind() == CsvBookingKind.BUY ? -1 : 1;
      boolean fits = units > 0 && price > 0 && priceCurrency.equals(row.currency())
          && Long.signum(row.amount()) == expectedSign
          && Math.abs(units * price * 100 - Math.abs(row.amount())) <= 1 + CENT_EPSILON;
      return fits ? new Execution(row, units, price) : null;
    } catch (NumberFormatException _) {
      return null;
    }
  }

  private ImportProperties toTradeProperties(Execution execution, String cashCurrency) {
    DegiroAccountRow row = execution.row();
    ImportProperties ip = toSecurityProperties(row.kind(), row);
    ip.setUnits(execution.units());
    ip.setQuotation(execution.price());
    ip.setCac(cashCurrency);
    ip.setOrder(row.order());
    return ip;
  }

  // Dividends
  // ----------------------------------------------------------------------------

  private static List<Object> dividendKey(DegiroAccountRow row) {
    return List.of(row.isin(), row.valueDate(), row.currency());
  }

  /** Cancellations and new bookings of the same dividend cancel each other out in the sum. */
  private DegiroBooking evaluateDividend(List<DegiroAccountRow> rows) {
    List<DegiroAccountRow> dividends = rows.stream().filter(r -> r.kind() == CsvBookingKind.DIVIDEND).toList();
    long gross = sum(dividends);
    long tax = gross - sum(rows);
    if (gross == 0 && tax == 0) {
      return DegiroBooking.dropped(CsvBookingKind.DIVIDEND, rows);
    }
    DegiroAccountRow lead = dividends.isEmpty() ? rows.getFirst() : dividends.getFirst();
    // A negative tax must not reach the position, which stores the absolute value of a tax
    if (gross <= 0 || tax < 0 || tax >= gross || !isValidIsin(lead.isin())) {
      return DegiroBooking.failed(lead.kind(), lead, rows, "gt.import.degiro.dividend", lead.valueDate().toString());
    }
    ImportProperties ip = toDividendProperties(CsvBookingKind.DIVIDEND, lead, gross - tax);
    ip.setTt1(tax == 0 ? null : toAmount(tax));
    return DegiroBooking.of(CsvBookingKind.DIVIDEND, lead, rows, List.of(ip));
  }

  private DegiroBooking evaluateCapitalRepayment(List<DegiroAccountRow> rows) {
    DegiroAccountRow lead = rows.getFirst();
    long sum = sum(rows);
    if (sum == 0) {
      return DegiroBooking.dropped(lead.kind(), rows);
    }
    if (sum < 0 || !isValidIsin(lead.isin())) {
      return DegiroBooking.failed(lead.kind(), lead, rows, "gt.import.degiro.dividend", lead.valueDate().toString());
    }
    ImportProperties ip = toDividendProperties(lead.kind(), lead, sum);
    ip.getKnownOtherFlags().add(ImportKnownOtherFlags.CAN_NO_TAX_ON_DIVIDEND_INTEREST);
    return DegiroBooking.of(lead.kind(), lead, rows, List.of(ip));
  }

  private ImportProperties toDividendProperties(CsvBookingKind kind, DegiroAccountRow lead, long net) {
    ImportProperties ip = toSecurityProperties(kind, lead);
    ip.setTa(toAmount(net));
    ip.setSf1(lead.valueDate().toString());
    ip.getKnownOtherFlags().add(ImportKnownOtherFlags.DIVIDEND_UNITS_BY_VALUE_DATE);
    return ip;
  }

  // Bookings without security
  // ----------------------------------------------------------------------------

  /**
   * Adds up the fees or the interest of a day. Several equal amounts of the same day would otherwise be taken for
   * duplicates.
   */
  private DegiroBooking evaluateDailySum(CsvBookingKind kind, List<DegiroAccountRow> rows) {
    long sum = sum(rows);
    if (sum == 0) {
      return DegiroBooking.dropped(kind, rows);
    }
    // The sign of a fee is inverted when the transaction is saved, so a credit is a negative fee
    return toCashBooking(kind, rows, kind == CsvBookingKind.FEE ? -sum : sum);
  }

  private DegiroBooking evaluatePayment(DegiroAccountRow row) {
    if (row.amount() == 0) {
      return DegiroBooking.dropped(row.kind(), List.of(row));
    }
    if (row.amount() > 0 != (row.kind() == CsvBookingKind.DEPOSIT)) {
      return DegiroBooking.failed(row, "gt.import.degiro.sign");
    }
    return toCashBooking(row.kind(), List.of(row), Math.abs(row.amount()));
  }

  private DegiroBooking toCashBooking(CsvBookingKind kind, List<DegiroAccountRow> rows, long total) {
    ImportProperties ip = toProperties(kind, rows.getFirst());
    ip.setTa(toAmount(total));
    return DegiroBooking.of(kind, rows.getFirst(), rows, List.of(ip));
  }

  /**
   * Pairs the currency exchanges of the same minute. Two lines are a pair; of more lines the neighbours must also fit
   * the printed exchange rate, because a wrong pair would give correct balances with wrong rates.
   */
  private void evaluateExchanges(List<DegiroAccountRow> rows) {
    List<DegiroBooking> pairs = new ArrayList<>();
    for (int i = 0; i + 1 < rows.size(); i += 2) {
      DegiroAccountRow a = rows.get(i);
      DegiroAccountRow b = rows.get(i + 1);
      boolean opposite = !a.currency().equals(b.currency()) && Long.signum(a.amount()) * Long.signum(b.amount()) < 0;
      if (opposite && (rows.size() == 2 || fitsPrintedRate(a, b))) {
        pairs.add(a.amount() < 0 ? toTransfer(a, b) : toTransfer(b, a));
      }
    }
    if (pairs.size() * 2 == rows.size()) {
      bookings.addAll(pairs);
    } else {
      rows.forEach(r -> bookings.add(DegiroBooking.failed(r, COUNTERPART_MISSING)));
    }
  }

  private static boolean fitsPrintedRate(DegiroAccountRow a, DegiroAccountRow b) {
    if (a.fx() == null == (b.fx() == null)) {
      return false;
    }
    DegiroAccountRow rated = a.fx() == null ? b : a;
    double other = Math.abs(rated == a ? b.amount() : a.amount()) * rated.fx();
    return Math.abs(Math.abs(rated.amount()) - other) <= 1 + rated.fx() + 0.001 * other;
  }

  private DegiroBooking toTransfer(DegiroAccountRow withdrawal, DegiroAccountRow deposit) {
    double rate = (double) deposit.amount() / Math.abs(withdrawal.amount());
    ImportProperties from = toProperties(CsvBookingKind.WITHDRAWAL, withdrawal);
    ImportProperties to = toProperties(CsvBookingKind.DEPOSIT, deposit);
    from.setTa(toAmount(Math.abs(withdrawal.amount())));
    to.setTa(toAmount(deposit.amount()));
    from.setCex(rate);
    to.setCex(rate);
    DegiroAccountRow lead = withdrawal.line() > deposit.line() ? withdrawal : deposit;
    return DegiroBooking.of(CsvBookingKind.FX, lead, List.of(withdrawal, deposit), List.of(from, to));
  }

  /** The two lines of a movement to or from the bank cancel each other out in the balance of the statement. */
  private void evaluateSweeps(List<DegiroAccountRow> rows) {
    List<DegiroAccountRow> open = new ArrayList<>(rows);
    while (!open.isEmpty()) {
      DegiroAccountRow row = open.removeFirst();
      DegiroAccountRow counterpart = open.stream()
          .filter(o -> row.amount() != null && o.amount() != null && Math.abs(row.amount() + o.amount()) <= 1)
          .findFirst().orElse(null);
      if (counterpart == null) {
        bookings.add(DegiroBooking.failed(row, COUNTERPART_MISSING));
      } else {
        open.remove(counterpart);
        bookings.add(DegiroBooking.dropped(CsvBookingKind.SWEEP, List.of(row, counterpart)));
      }
    }
  }

  // Helpers
  // ----------------------------------------------------------------------------

  private ImportProperties toProperties(CsvBookingKind kind, DegiroAccountRow row) {
    ImportProperties ip = new ImportProperties(template.getTransactionTypesMap(),
        template.getImportKnownOtherFlagsSet().clone(), row.line(), template.getIgnoreTaxOnDivInt());
    ip.setCalcRoundingMap(template.getCalcRoundingMap());
    ip.setTransType(kind.name());
    ip.setDatetime(row.time());
    ip.setCac(row.currency());
    return ip;
  }

  private ImportProperties toSecurityProperties(CsvBookingKind kind, DegiroAccountRow row) {
    ImportProperties ip = toProperties(kind, row);
    ip.setCin(row.currency());
    ip.setIsin(row.isin());
    ip.setSn(shortProduct(row));
    return ip;
  }

  static String shortProduct(DegiroAccountRow row) {
    return StringUtils.truncate(StringUtils.trimToNull(row.product()), MAX_LENGTH_PRODUCT);
  }

  static boolean isValidIsin(String isin) {
    return !isin.isBlank() && new ISINValidator().isValid(isin, null);
  }

  static double toAmount(long cents) {
    return cents / 100.0;
  }

  private static long sum(List<DegiroAccountRow> rows) {
    return rows.stream().mapToLong(DegiroAccountRow::amount).sum();
  }

  /**
   * Proves that no line was lost or used twice and that every position moves as much money as its lines. A violation is
   * an error of this class and not of the file.
   */
  private void checkComplete(List<DegiroAccountRow> rows) {
    List<Integer> used = bookings.stream().flatMap(b -> b.rows().stream()).map(DegiroAccountRow::line).sorted()
        .toList();
    if (!used.equals(rows.stream().map(DegiroAccountRow::line).sorted().toList())) {
      throw new IllegalStateException("Lines of the account statement are lost or used twice");
    }
    for (DegiroBooking booking : bookings) {
      Map<String, Long> effects = new HashMap<>();
      booking.properties().stream().filter(ip -> ip.getTa() != null)
          .forEach(ip -> effects.merge(ip.getCac(), cashEffect(ip), Long::sum));
      effects.forEach((currency, effect) -> {
        long expected = sum(booking.rows().stream().filter(r -> r.currency().equals(currency)).toList());
        if (expected != effect) {
          throw new IllegalStateException("Amount differs from line " + booking.lead().line());
        }
      });
    }
  }

  private static long cashEffect(ImportProperties ip) {
    long cents = Math.round(ip.getTa() * 100);
    TransactionType type = ip.getTransactionType();
    return type == TransactionType.ACCUMULATE || type == TransactionType.WITHDRAWAL || type == TransactionType.FEE
        ? -cents
        : cents;
  }
}
