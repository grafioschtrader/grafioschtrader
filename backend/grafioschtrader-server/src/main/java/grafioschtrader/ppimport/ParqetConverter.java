package grafioschtrader.ppimport;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import grafioschtrader.GlobalConstants;
import grafioschtrader.common.MinorCurrencyUnit;
import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.ppimport.PpClientData.Account;
import grafioschtrader.ppimport.PpClientData.Depot;
import grafioschtrader.ppimport.PpClientData.Instrument;
import grafioschtrader.ppimport.PpClientData.Notice;
import grafioschtrader.ppimport.PpClientData.PpBooking;
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;
import grafioschtrader.ppimport.PpClientData.Rejection;
import grafioschtrader.ppimport.PpClientData.Unit;
import grafioschtrader.types.PpFindingCode;

/**
 * Turns the activities of one Parqet portfolio into the import model. Parqet links no security booking to a cash
 * holding, so the converter chooses the settlement account of each row by broker and currency and lets the pipeline
 * fund it. One instance converts one file.
 */
final class ParqetConverter {
  /** Name of the portfolio, the empty broker and the group that keeps all accounts in one proposal. */
  static final String GROUP = "Parqet";
  private static final String NOTE_PREFIX = "PQ";
  private static final DateTimeFormatter GERMAN_DATE = DateTimeFormatter.ofPattern("dd.MM.uuuu");
  /** Relative tolerance of the comparison of price × shares with the amount. */
  private static final double PRICE_TOLERANCE = 0.01;

  private final boolean dated;
  private final Map<String, Account> accounts = new LinkedHashMap<>();
  private final Map<String, Depot> depots = new LinkedHashMap<>();
  private final Map<String, Instrument> instruments = new LinkedHashMap<>();
  private final List<PpBooking> bookings = new ArrayList<>();
  private final List<Rejection> errors = new ArrayList<>();
  private final List<Notice> warnings = new ArrayList<>();
  private final Map<String, Integer> ignored = new LinkedHashMap<>(), conversions = new HashMap<>();
  private final Map<String, Integer> frequencies = new LinkedHashMap<>();
  private final Set<String> percentQuoted = new HashSet<>();
  /** Holdings whose rows describe a cash account, keyed by holding. */
  private final Map<String, Map<String, String>> cash = new LinkedHashMap<>();
  private ImportContext context;
  private boolean needsZone;

  /**
   * @param dated whether the file has a {@code date} column; otherwise {@code datetime} is converted with the zone
   */
  ParqetConverter(boolean dated) {
    this.dated = dated;
  }

  /**
   * Build the import model of one export.
   *
   * @param records rows keyed by lower-case column name, in file order
   * @param context zone, today, accepted currencies and locale of the request
   * @return funded model with the prefix {@value #NOTE_PREFIX}
   */
  PpClientData convert(List<Map<String, String>> records, ImportContext context) {
    this.context = context;
    findCash(records);
    for (int i = 0; i < records.size(); i++)
      row(records.get(i), i + 2);
    if (needsZone && !context.zoneGiven())
      warnings.add(new Notice(PpFindingCode.ZONE, context.zone().getId()));
    String base = frequencies.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");
    return new PpClientData(0, base, List.copyOf(accounts.values()), List.copyOf(depots.values()),
        List.copyOf(instruments.values()), List.copyOf(bookings), List.of(), ignored, conversions, true, List.of(),
        errors, NOTE_PREFIX, Set.of(), Map.of(), warnings, dated ? "" : context.zone().getId(), Map.of(Kind.PURCHASE,
            "Buy", Kind.SALE, "Sell", Kind.INBOUND_DELIVERY, "TransferIn", Kind.OUTBOUND_DELIVERY, "TransferOut"));
  }

  /**
   * A holding is cash when Parqet says so. An export without {@code assettype} gives no such column; a holding that
   * then has neither identifier nor shares nor a trade is taken as cash.
   */
  private void findCash(List<Map<String, String>> records) {
    Map<String, Boolean> candidates = new LinkedHashMap<>();
    Map<String, Map<String, String>> first = new HashMap<>();
    for (var r : records) {
      String holding = holding(r), asset = text(r, "assettype");
      first.putIfAbsent(holding, r);
      boolean looksCash = asset.isEmpty()
          ? identifier(r).isEmpty() && text(r, "wkn").isEmpty() && number(r, "shares") == 0
              && !Set.of("buy", "sell", "dividend").contains(type(r))
          : asset.equalsIgnoreCase("cash");
      candidates.merge(holding, looksCash, Boolean::logicalAnd);
    }
    candidates.forEach((holding, isCash) -> {
      if (isCash)
        cash.put(holding, first.get(holding));
    });
    cash.forEach((holding, r) -> {
      String currency = currency(r);
      if (currency == null)
        return;
      String nickname = text(r, "holdingnickname");
      String name = nickname.isEmpty() ? text(r, "holdingname") : nickname;
      accounts.put("cash:" + holding,
          new Account("cash:" + holding, name.isEmpty() ? GROUP + " " + currency : name, currency, "", false, GROUP));
    });
  }

  private void row(Map<String, String> r, int number) {
    LocalDateTime time = time(r);
    if (time.toLocalDate().isAfter(context.today())) {
      count("future");
      return;
    }
    String holding = holding(r), id = "row:" + number + ":" + holding;
    String currency = currency(r);
    if (currency == null) {
      errors.add(new Rejection(PpFindingCode.CURRENCY, id));
      return;
    }
    double divider = MinorCurrencyUnit.isMinorUnit(text(r, "currency")) ? MinorCurrencyUnit.MINOR_TO_MAJOR_DIVIDER : 1;
    if (divider != 1)
      conversions.merge(text(r, "currency") + " → " + currency, 1, Integer::sum);
    String type = type(r);
    double price = Math.abs(number(r, "price")) / divider, shares = Math.abs(number(r, "shares"));
    double amount = number(r, "amount") / divider;
    // Parqet's import format allows the amount to be left out of a trade; it is then price × shares.
    if (amount == 0 && Set.of("buy", "sell", "dividend").contains(type))
      amount = price * shares;
    var row = new Row(id, time, currency, price, shares, amount, number(r, "tax") / divider, number(r, "fee") / divider,
        note(r));
    frequencies.merge(currency, 1, Integer::sum);
    if (cash.containsKey(holding))
      cashRow(r, row, type, "cash:" + holding);
    else
      securityRow(r, row, type, holding);
  }

  private record Row(String id, LocalDateTime time, String currency, double price, double shares, double amount,
      double tax, double fee, String note) {
    double taxPaid() {
      return Math.max(tax, 0);
    }

    double taxCredit() {
      return Math.max(-tax, 0);
    }
  }

  private void cashRow(Map<String, String> r, Row row, String type, String account) {
    switch (type) {
    case "transferin", "deposit" -> add(row, Kind.DEPOSIT, account, "", "", Math.abs(row.amount()), 0, List.of());
    case "transferout", "withdrawal" -> add(row, Kind.REMOVAL, account, "", "", Math.abs(row.amount()), 0, List.of());
    case "interest" -> {
      if (row.amount() >= 0) {
        add(row, Kind.INTEREST, account, "", "", row.amount() - Math.abs(row.fee()) - row.taxPaid(), 0, taxUnit(row));
        taxCredit(row, account, "");
      } else
        add(row, Kind.INTEREST_CHARGE, account, "", "", -row.amount() + Math.abs(row.fee()), 0, List.of());
    }
    case "cost", "feestaxes" -> cost(row, account, "", text(r, "holdingname"));
    default -> count("unknowntypes");
    }
  }

  private void securityRow(Map<String, String> r, Row row, String type, String holding) {
    String instrument = "holding:" + holding;
    String depot = depot(text(r, "broker"));
    String account = settlement(text(r, "broker"), row.currency());
    double fee = Math.abs(row.fee()), gross = Math.abs(row.amount());
    var costs = new ArrayList<Unit>();
    if (fee > 0)
      costs.add(new Unit(Unit.Kind.FEE, fee, row.currency(), 0, "", 0));
    costs.addAll(taxUnit(row));
    switch (type) {
    case "buy" -> trade(r, row, Kind.PURCHASE, account, depot, instrument, gross + fee + row.taxPaid(), costs);
    case "sell" -> trade(r, row, Kind.SALE, account, depot, instrument, gross - fee - row.taxPaid(), costs);
    case "dividend", "interest" -> {
      if (row.amount() < 0) {
        errors.add(new Rejection(PpFindingCode.PQ_INTEREST, row.id()));
        return;
      }
      trade(r, row, Kind.DIVIDEND, account, depot, instrument, gross - fee - row.taxPaid(), costs);
    }
    // A delivery without value keeps the amount zero, so the completion values it at GT's close.
    case "transferin" -> trade(r, row, Kind.INBOUND_DELIVERY, account, depot, instrument,
        gross == 0 ? 0 : gross + fee + row.taxPaid(), costs);
    case "transferout" -> trade(r, row, Kind.OUTBOUND_DELIVERY, account, depot, instrument,
        gross == 0 ? 0 : gross - fee - row.taxPaid(), costs);
    case "cost", "feestaxes" -> cost(row, account, depot, text(r, "holdingname"));
    default -> count("unknowntypes");
    }
  }

  private void trade(Map<String, String> r, Row row, Kind kind, String account, String depot, String instrument,
      double amount, List<Unit> costs) {
    var security = instruments.computeIfAbsent(instrument, _ -> instrument(r, instrument));
    var units = new ArrayList<>(costs);
    double rate = number(r, "fxrate");
    String original = original(r);
    // Assumption until a real export confirms it: fxrate converts the original currency into the row currency.
    if (!original.isEmpty() && !original.equals(row.currency()) && rate > 0 && row.amount() != 0)
      units.add(new Unit(Unit.Kind.GROSS_VALUE, Math.abs(row.amount()), row.currency(), Math.abs(row.amount()) / rate,
          original, rate));
    if (kind != Kind.DIVIDEND && row.shares() > 0 && row.price() > 0 && row.amount() != 0)
      checkPrice(row, rate, security);
    add(row, kind, account, depot, instrument, amount, kind == Kind.DIVIDEND && row.shares() == 0 ? 0 : row.shares(),
        units);
    taxCredit(row, account, depot);
  }

  /**
   * {@code price × shares} must give the amount, also when one of them is in the original currency. A price in percent
   * of the nominal value is a bond: it raises no deviation, but a hint once per instrument, because the bond choice of
   * the mapping then divides the units by 100.
   */
  private void checkPrice(Row row, double rate, Instrument security) {
    double value = row.price() * row.shares(), amount = Math.abs(row.amount());
    for (double factor : new double[] { 1, rate, rate > 0 ? 1 / rate : 0 })
      if (factor > 0 && Math.abs(value * factor - amount) <= PRICE_TOLERANCE * amount)
        return;
    if (Math.abs(value / 100 - amount) <= PRICE_TOLERANCE * amount) {
      if (percentQuoted.add(security.id()))
        warnings.add(new Notice(PpFindingCode.PQ_BOND_PERCENT, security.name()));
      return;
    }
    warnings.add(new Notice(PpFindingCode.PQ_PRICE, security.name() + " " + row.id()));
  }

  /** Parqet's own cash CSV writes a cost into the amount and repeats it in tax and fee; it is counted once. */
  private void cost(Row row, String account, String depot, String holding) {
    double total = row.amount() != 0 ? row.amount() : row.fee() + row.tax();
    if (total == 0) {
      count("zerofees");
      return;
    }
    String note = (holding + " " + row.note()).strip();
    add(new Row(row.id(), row.time(), row.currency(), 0, 0, 0, 0, 0, note), total > 0 ? Kind.FEE : Kind.FEE_REFUND,
        account, depot, "", Math.abs(total), 0, List.of());
  }

  private void taxCredit(Row row, String account, String depot) {
    if (row.taxCredit() <= 0)
      return;
    bookings.add(new PpBooking(row.id() + ":tax", Kind.TAX_REFUND, account, depot, "", "", row.time(), null,
        row.currency(), row.taxCredit(), 0, row.note(), "", List.of(), null));
    warnings.add(new Notice(PpFindingCode.PQ_TAX_CREDIT, row.id()));
  }

  private static List<Unit> taxUnit(Row row) {
    return row.taxPaid() > 0 ? List.of(new Unit(Unit.Kind.TAX, row.taxPaid(), row.currency(), 0, "", 0)) : List.of();
  }

  private void add(Row row, Kind kind, String account, String depot, String instrument, double amount, double shares,
      List<Unit> units) {
    if (!Double.isFinite(amount))
      throw PpFileReader.invalid("unknown.format");
    bookings.add(new PpBooking(row.id(), kind, account, depot, "", "", row.time(), null, row.currency(), amount, shares,
        row.note(), instrument, List.copyOf(units), null));
  }

  private Instrument instrument(Map<String, String> r, String id) {
    String identifier = identifier(r), asset = text(r, "assettype"), original = original(r);
    String isin = EquityIdentifiers.validIsin(identifier);
    String currency = original.isEmpty() ? currency(r) : original;
    if (!context.currencies().contains(currency))
      errors.add(new Rejection(PpFindingCode.CURRENCY, id));
    String name = text(r, "holdingname");
    boolean noProposal = !asset.isEmpty() && !asset.equalsIgnoreCase("security");
    return new Instrument(id, name.isEmpty() ? identifier : name, currency, "", isin == null ? "" : isin,
        text(r, "wkn"), isin == null ? identifier : "", asset, false, List.of(), List.of(), "", noProposal,
        original.isEmpty(), text(r, "exchange"));
  }

  private String depot(String broker) {
    String id = "broker:" + broker;
    depots.computeIfAbsent(id, _ -> new Depot(id, brokerName(broker), "", "", false, GROUP));
    return id;
  }

  /**
   * Show a broker key such as {@code trade_republic} as {@code Trade Republic}; keep a name that is already written.
   *
   * @param broker key or name from the export, may be empty
   * @return display name of the securities account
   */
  static String brokerName(String broker) {
    if (broker.isBlank())
      return GROUP;
    if (!broker.equals(broker.toLowerCase(Locale.ROOT)) && !broker.contains("_"))
      return broker;
    var words = new ArrayList<String>();
    for (String word : broker.replace('_', ' ').strip().split("\\s+"))
      words.add(word.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1));
    return String.join(" ", words);
  }

  /**
   * The cash holding of the broker in this currency, else the only cash holding in the currency, else an account
   * created for broker and currency.
   */
  private String settlement(String broker, String currency) {
    var inCurrency = cash.entrySet().stream().filter(e -> currency.equals(currency(e.getValue())))
        .map(Map.Entry::getKey).toList();
    var ofBroker = inCurrency.stream().filter(h -> text(cash.get(h), "broker").equals(broker)).toList();
    if (ofBroker.size() == 1)
      return "cash:" + ofBroker.getFirst();
    if (inCurrency.size() == 1)
      return "cash:" + inCurrency.getFirst();
    String id = "settle:" + broker + ":" + currency;
    accounts.computeIfAbsent(id, _ -> {
      String suffix = " " + currency, name = brokerName(broker);
      int max = GlobalConstants.FIELD_SIZE_MAX_Securitycashaccount_Name - suffix.length();
      return new Account(id, (name.length() > max ? name.substring(0, max).stripTrailing() : name) + suffix, currency,
          "", false, GROUP);
    });
    return id;
  }

  private LocalDateTime time(Map<String, String> r) {
    if (!dated) {
      needsZone = true;
      return LocalDateTime.ofInstant(Instant.parse(text(r, "datetime")), context.zone());
    }
    String date = text(r, "date"), time = text(r, "time");
    LocalDate day = date.contains(".") ? LocalDate.parse(date, GERMAN_DATE) : LocalDate.parse(date);
    return time.isEmpty() ? day.atStartOfDay() : day.atTime(LocalTime.parse(time.length() == 5 ? time + ":00" : time));
  }

  /** Major currency of the row, null when it is absent or not supported. */
  private String currency(Map<String, String> r) {
    String code = text(r, "currency").toUpperCase(Locale.ROOT);
    if (MinorCurrencyUnit.isMinorUnit(text(r, "currency")))
      code = MinorCurrencyUnit.getMajorCurrency(text(r, "currency"));
    return code.isEmpty() || !context.currencies().contains(code) ? null : code;
  }

  private static String original(Map<String, String> r) {
    String code = text(r, "originalcurrency");
    return MinorCurrencyUnit.isMinorUnit(code) ? MinorCurrencyUnit.getMajorCurrency(code)
        : code.toUpperCase(Locale.ROOT);
  }

  private static String holding(Map<String, String> r) {
    String holding = text(r, "holding");
    return holding.isEmpty() ? text(r, "assettype") + ":" + identifier(r) + ":" + original(r) : holding;
  }

  private static String identifier(Map<String, String> r) {
    String identifier = text(r, "identifier");
    return identifier.isEmpty() ? text(r, "isin") : identifier;
  }

  private static String note(Map<String, String> r) {
    for (String column : List.of("note", "notes", "description"))
      if (!text(r, column).isEmpty())
        return text(r, column);
    return "";
  }

  private static String type(Map<String, String> r) {
    return text(r, "type").toLowerCase(Locale.ROOT).replace("_", "").replace(" ", "");
  }

  private void count(String category) {
    ignored.merge(category, 1, Integer::sum);
  }

  static String text(Map<String, String> r, String column) {
    String value = r.get(column);
    return value == null ? "" : value.strip();
  }

  /**
   * Parse a number in either notation. With both separators the last one is the decimal separator; a single kind is
   * always the decimal separator, as the export writes no thousands separator on its own.
   *
   * @param r      row
   * @param column lower-case column name
   * @return value, zero for an empty field
   */
  static double number(Map<String, String> r, String column) {
    return number(text(r, column));
  }

  static double number(String text) {
    String value = text.replace(" ", "").replace("'", "");
    if (value.isEmpty())
      return 0;
    int comma = value.lastIndexOf(','), dot = value.lastIndexOf('.');
    if (comma >= 0 && dot >= 0)
      value = comma > dot ? value.replace(".", "").replace(',', '.') : value.replace(",", "");
    else
      value = value.replace(',', '.');
    double result = Double.parseDouble(value);
    if (!Double.isFinite(result))
      throw new NumberFormatException(text);
    return result;
  }
}
