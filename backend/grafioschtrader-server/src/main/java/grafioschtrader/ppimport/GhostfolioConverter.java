package grafioschtrader.ppimport;

import java.time.*;
import java.util.*;

import org.springframework.context.MessageSource;

import grafioschtrader.common.MinorCurrencyUnit;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.ppimport.PpClientData.*;
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;
import grafioschtrader.types.PpFindingCode;
import tools.jackson.databind.JsonNode;

/** One export per instance. References are resolved only for activities that survive filtering. */
final class GhostfolioConverter {
  private static final String DRAFT = "0c077abd-eca2-4cbb-818c-6cefbf2d169a";
  private static final String EXCLUDED = "f2e868af-8333-459f-b161-cbc6544c24bd";
  private static final String UNASSIGNED = "ghostfolio:unassigned";
  private final MessageSource messages;
  private final int version;
  private final Map<String, Account> accounts = new LinkedHashMap<>();
  private final Map<String, Depot> depots = new LinkedHashMap<>();
  private final Map<String, Instrument> instruments = new LinkedHashMap<>();
  private final Map<String, JsonNode> profiles = new HashMap<>();
  private final Map<String, String> platforms = new HashMap<>();
  private final List<Balance> balances = new ArrayList<>();
  private final List<Rejection> errors = new ArrayList<>();
  private final List<Notice> warnings = new ArrayList<>();
  private final List<PpBooking> bookings = new ArrayList<>();
  private final Map<String, Integer> ignored = new LinkedHashMap<>(), conversions = new HashMap<>();
  private ImportContext context;
  private String base;
  private boolean needsZone;
  private int excluded;

  GhostfolioConverter(MessageSource messages, int version) {
    this.messages = messages;
    this.version = version;
  }

  PpClientData convert(JsonNode root, ImportContext context) {
    this.context = context;
    var names = new HashMap<String, String>();
    for (var platform : root.path("platforms"))
      names.put(text(platform, "id"), text(platform, "name"));
    count("platforms", root.path("platforms").size());
    count("tags", root.path("tags").size());
    for (var profile : root.path("assetProfiles")) {
      profiles.put(key(profile), profile);
      for (String field : List.of("countries", "sectors", "holdings"))
        count("profiledata", profile.path(field).size());
    }
    var frequencies = new LinkedHashMap<String, Integer>();
    for (var account : root.path("accounts")) {
      readAccount(account, names);
      frequencies.merge(text(account, "currency"), 1, Integer::sum);
    }
    base = text(root.path("user").path("settings"), "currency");
    if (base.isBlank())
      base = frequencies.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");
    if (!base.isBlank() && !context.currencies().contains(base))
      errors.add(new Rejection(PpFindingCode.CURRENCY, base));
    for (var row : root.path("activities"))
      activity(row);
    if (needsZone && !context.zoneGiven())
      warnings.add(new Notice(PpFindingCode.ZONE, context.zone().getId()));
    if (excluded > 0)
      warnings.add(new Notice(PpFindingCode.GF_EXCLUDED, Integer.toString(excluded)));
    if (version > 3)
      warnings.add(new Notice(PpFindingCode.VERSION, Integer.toString(version)));
    return new PpClientData(version, base, List.copyOf(accounts.values()), List.copyOf(depots.values()),
        List.copyOf(instruments.values()), List.copyOf(bookings), List.of(), ignored, conversions, true, balances,
        errors, "GF", Set.of(), platforms, warnings, context.zone().getId(),
        Map.of(Kind.PURCHASE, "BUY", Kind.SALE, "SELL"));
  }

  private void readAccount(JsonNode a, Map<String, String> names) {
    String id = text(a, "id"), currency = text(a, "currency");
    if (id.isBlank() || id.equals(UNASSIGNED) || accounts.containsKey(id))
      throw PpFileReader.invalid("unknown.format");
    if (!context.currencies().contains(currency))
      errors.add(new Rejection(PpFindingCode.CURRENCY, id));
    accounts.put(id, new Account(id, text(a, "name"), currency, text(a, "comment"), false));
    if (tag(a, EXCLUDED))
      excluded++;
    String platform = names.get(text(a, "platformId"));
    if (platform != null)
      platforms.put(id, platform);
    for (var balance : a.path("balances")) {
      var day = date(balance);
      if (!day.isAfter(context.today()))
        balances.add(new Balance(id, day, number(balance, "value"), text(balance, "comment")));
    }
  }

  private void activity(JsonNode row) {
    if (tag(row, DRAFT)) {
      count("drafts", 1);
      return;
    }
    var day = date(row);
    if (day.isAfter(context.today())) {
      count("future", 1);
      return;
    }
    String type = text(row, "type");
    Kind kind = switch (type) {
    case "BUY" -> Kind.PURCHASE;
    case "SELL" -> Kind.SALE;
    case "DIVIDEND" -> Kind.DIVIDEND;
    case "INTEREST" -> Kind.INTEREST;
    case "FEE" -> Kind.FEE;
    default -> null;
    };
    if (kind == null) {
      count(type.equals("LIABILITY") ? "liabilities" : "unknowntypes", 1);
      return;
    }
    String id = text(row, "id");
    double quantity = number(row, "quantity"), price = number(row, "unitPrice"), fee = number(row, "fee");
    if (quantity < 0 || price < 0 || fee < 0) {
      errors.add(new Rejection(PpFindingCode.GF_NEGATIVE, id));
      return;
    }
    var profile = profiles.get(key(row));
    String currency = fallback(text(row, "currency"), text(profile, "currency"));
    if (MinorCurrencyUnit.isMinorUnit(currency)) {
      price /= MinorCurrencyUnit.MINOR_TO_MAJOR_DIVIDER;
      fee /= MinorCurrencyUnit.MINOR_TO_MAJOR_DIVIDER;
      var major = MinorCurrencyUnit.getMajorCurrency(currency);
      conversions.merge(currency + " → " + major, 1, Integer::sum);
      currency = major;
    }
    if (!context.currencies().contains(currency)) {
      errors.add(new Rejection(PpFindingCode.CURRENCY, id));
      return;
    }
    double amount = quantity * price + (kind == Kind.PURCHASE || kind == Kind.FEE ? fee : -fee);
    if (!Double.isFinite(amount))
      throw PpFileReader.invalid("unknown.format");
    if (kind == Kind.FEE && amount == 0) {
      count("zerofees", 1);
      return;
    }
    var account = account(row);
    if (account == null) {
      errors.add(new Rejection(PpFindingCode.REFERENCE, id));
      return;
    }
    if (tag(row, EXCLUDED))
      excluded++;
    boolean trade = kind != Kind.INTEREST && kind != Kind.FEE;
    String note = text(row, "comment"), depot = "", instrument = "";
    List<Unit> units = List.of();
    if (trade) {
      instrument = key(row);
      if (!instruments.containsKey(instrument))
        instruments.put(instrument, instrument(row, profile, currency));
      depot = account.id() + ":depot";
      depots.putIfAbsent(depot, new Depot(depot, account.name(), account.id(), "", false));
      if (fee > 0)
        units = List.of(new Unit(Unit.Kind.FEE, fee, currency, 0, "", 0));
    } else
      note = (text(profile, "name") + " " + note).strip();
    bookings.add(new PpBooking(id, kind, account.id(), depot, "", "", day.atStartOfDay(), null, currency, amount,
        trade ? quantity : 0, note, instrument, units, null));
  }

  private Account account(JsonNode row) {
    String id = text(row, "accountId");
    if (!id.isBlank())
      return accounts.get(id);
    if (base.isBlank())
      return null;
    return accounts.computeIfAbsent(UNASSIGNED,
        k -> new Account(k, messages.getMessage("GF_UNASSIGNED", null, context.locale()), base, "", false));
  }

  private Instrument instrument(JsonNode row, JsonNode profile, String currency) {
    String feed = text(row, "dataSource"), symbol = text(row, "symbol"), isin = text(profile, "isin");
    String quote = fallback(text(profile, "currency"), currency);
    if (MinorCurrencyUnit.isMinorUnit(quote))
      quote = MinorCurrencyUnit.getMajorCurrency(quote);
    if (!context.currencies().contains(quote))
      errors.add(new Rejection(PpFindingCode.CURRENCY, text(row, "id")));
    String asset = text(profile, "assetClass");
    boolean custom = feed.equals("MANUAL")
        && (isin.isBlank() || (!asset.isBlank() && !Set.of("EQUITY", "FIXED_INCOME", "COMMODITY").contains(asset)));
    boolean noProposal = custom || feed.equals("COINGECKO") || text(profile, "assetSubClass").equals("CRYPTOCURRENCY")
        || feed.equals("YAHOO") && symbol.matches(".+-[A-Z]{3}");
    String connector = switch (feed) {
    case "YAHOO" -> BaseFeedConnector.ID_PREFIX + "yahoo";
    case "EOD_HISTORICAL_DATA" -> BaseFeedConnector.ID_PREFIX + "eodhistoricaldata";
    case "ALPHA_VANTAGE" -> BaseFeedConnector.ID_PREFIX + "alphavantage";
    default -> "";
    };
    return new Instrument(key(row), fallback(text(profile, "name"), symbol), quote, "", isin, "", symbol, feed, false,
        List.of(), List.of(), connector, noProposal);
  }

  private LocalDate date(JsonNode row) {
    var utc = Instant.parse(text(row, "date")).atZone(ZoneOffset.UTC);
    if (utc.toLocalTime().equals(LocalTime.MIDNIGHT))
      return utc.toLocalDate();
    needsZone = true;
    return utc.withZoneSameInstant(context.zone()).toLocalDate();
  }

  private static boolean tag(JsonNode row, String id) {
    for (var tag : row.path("tags"))
      if (id.equals(tag.isString() ? tag.asString() : text(tag, "id")))
        return true;
    return false;
  }

  private void count(String category, int amount) {
    if (amount > 0)
      ignored.merge(category, amount, Integer::sum);
  }

  private static String fallback(String value, String alternative) {
    return value.isBlank() ? alternative : value;
  }

  private static String key(JsonNode row) {
    return text(row, "dataSource") + ":" + text(row, "symbol");
  }

  static String text(JsonNode node, String key) {
    return node != null && node.path(key).isString() ? node.path(key).asString() : "";
  }

  private static double number(JsonNode row, String key) {
    var value = row.path(key);
    if (value.isMissingNode() && key.equals("fee"))
      return 0;
    if (!value.isNumber() || !Double.isFinite(value.doubleValue()))
      throw PpFileReader.invalid("unknown.format");
    return value.doubleValue();
  }
}
