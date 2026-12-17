package grafioschtrader.ppimport;

import java.time.LocalDate;
import java.util.*;
import java.util.function.ToIntFunction;

import grafiosch.common.DataHelper;
import grafioschtrader.entities.Security;
import grafioschtrader.ppimport.PpClientData.*;
import grafioschtrader.ppimport.PpImportPlanner.Pair;
import grafioschtrader.ppimport.PpImportPlanner.Rate;

/** Resolve monetary components before the ledger or planner derives prices. */
final class PpCurrencyCompletion {
  record SecurityDay(String instrument, LocalDate date) {
  }

  interface Rule {
    PpClientData apply(PpClientData data, Map<String, Security> securities, Map<SecurityDay, Double> prices);
  }

  private final ToIntFunction<String> precision;
  private final List<Rule> rules;

  PpCurrencyCompletion(ToIntFunction<String> precision, Rule... rules) {
    this.precision = precision;
    this.rules = List.of(rules);
  }

  PpClientData complete(PpClientData data, Map<String, Security> securities, Map<Rate, Double> closes) {
    return complete(data, securities, closes, Map.of());
  }

  PpClientData complete(PpClientData data, Map<String, Security> securities, Map<Rate, Double> closes,
      Map<SecurityDay, Double> prices) {
    if (!data.fundCash())
      return data;
    for (var rule : rules)
      data = rule.apply(data, securities, prices);
    var open = new HashSet<>(data.pending());
    var currencies = currencies(data, securities);
    var result = new ArrayList<PpBooking>();
    for (var b : data.bookings()) {
      var route = currencies.route(b);
      if (route == null || open.contains(b.id())) {
        result.add(b);
        continue;
      }
      double k = rate(closes, route.first()), r = rate(closes, route.second());
      if (k <= 0 || r <= 0) {
        open.add(b.id());
        result.add(b);
        continue;
      }
      result.add(convert(b, route, k, r));
    }
    return data.withBookings(List.copyOf(result), Set.copyOf(open));
  }

  /** Rate collection and conversion must agree on the intermediate currency. */
  static Set<Rate> required(PpClientData data, Map<String, Security> securities) {
    if (!data.fundCash())
      return Set.of();
    var currencies = currencies(data, securities);
    Set<Rate> rates = new HashSet<>();
    for (var b : data.bookings()) {
      var route = currencies.route(b);
      if (route != null) {
        if (route.first() != null)
          rates.add(route.first());
        if (route.second() != null)
          rates.add(route.second());
      }
    }
    return rates;
  }

  private record Route(String account, String security, Rate first, Rate second) {
  }

  private record Currencies(Map<String, String> accounts, Map<String, String> instruments) {
    Route route(PpBooking b) {
      String a = accounts.get(b.account().isBlank() ? b.depot() : b.account());
      String s = b.instrument().isBlank() ? a : instruments.get(b.instrument());
      String x = b.currency();
      if (a == null || s == null || b.gross() != null || x.equals(a) && a.equals(s))
        return null;
      return new Route(a, s, x.equals(a) || x.equals(s) ? null : new Rate(new Pair(x, s), b.date()),
          s.equals(a) ? null : new Rate(new Pair(s, a), b.date()));
    }
  }

  private static Currencies currencies(PpClientData data, Map<String, Security> securities) {
    Map<String, String> accounts = new HashMap<>(), instruments = new HashMap<>();
    data.accounts().forEach(a -> accounts.put(a.id(), a.currency()));
    data.depots().forEach(d -> accounts.put(d.id(), accounts.get(d.reference())));
    data.instruments().forEach(i -> instruments.put(i.id(), i.currency()));
    securities.forEach((id, s) -> instruments.put(id, s.getCurrency()));
    return new Currencies(accounts, instruments);
  }

  private static double rate(Map<Rate, Double> closes, Rate key) {
    if (key == null)
      return 1;
    var value = closes.get(key);
    return value == null || !Double.isFinite(value) ? 0 : value;
  }

  private PpBooking convert(PpBooking b, Route route, double k, double r) {
    String a = route.account(), s = route.security();
    int digits = precision.applyAsInt(a);
    boolean settled = b.currency().equals(a);
    double gross = b.grossValue(b.currency());
    double foreign = settled ? gross / r : gross * k;
    double local = settled ? gross : DataHelper.round(foreign * r, digits);
    var units = new ArrayList<Unit>();
    double costs = 0;
    for (var u : b.units()) {
      double cost = settled ? u.amount() : DataHelper.round(u.amount() * k * r, digits);
      costs += cost;
      units.add(settled ? u : new Unit(u.kind(), cost, a, 0, "", 0));
    }
    if (!s.equals(a))
      units.add(new Unit(Unit.Kind.GROSS_VALUE, local, a, foreign, s, r));
    double amount = switch (b.kind()) {
    case PURCHASE, INBOUND_DELIVERY -> local + costs;
    case SALE, DIVIDEND, OUTBOUND_DELIVERY -> local - costs;
    default -> local;
    };
    return new PpBooking(b.id(), b.kind(), b.account(), b.depot(), b.otherAccount(), b.otherDepot(), b.time(),
        b.exDate(), a, amount, b.shares(), b.note(), b.instrument(), units, b.targetAmount());
  }
}
