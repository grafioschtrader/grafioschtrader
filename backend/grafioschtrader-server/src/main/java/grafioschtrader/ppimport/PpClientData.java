package grafioschtrader.ppimport;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import grafioschtrader.ppimport.PpWire.Entry.Kind;

/** Request-local snapshot in major currencies and GT units. Empty references mean absent PP fields. */
public record PpClientData(int version, String baseCurrency, List<Account> accounts, List<Depot> depots,
    List<Instrument> instruments, List<PpBooking> bookings, List<Watch> watches, Map<String, Integer> ignored,
    Map<String, Integer> conversions) {

  public record Account(String id, String name, String currency, String note, boolean retired) {}
  public record Depot(String id, String name, String reference, String note, boolean retired) {}
  public record Watch(String name, List<String> members) {}
  public record Quote(LocalDate date, double close) {}
  public record Event(PpWire.Event.Kind kind, LocalDate date, String details) {}
  public record Instrument(String id, String name, String currency, String target, String isin, String wkn,
      String ticker, String feed, boolean retired, List<Quote> prices, List<Event> events) {}
  public record Unit(PpWire.Cost.Kind kind, double amount, String currency, double fxAmount, String fx, double rate) {}

  public record PpBooking(String id, Kind kind, String account, String depot, String otherAccount, String otherDepot,
      LocalDateTime time, LocalDate exDate, String currency, double amount, double shares, String note,
      String instrument, List<Unit> units, Double targetAmount) {

    public LocalDate date() {
      return time.toLocalDate();
    }

    public Unit gross() {
      return units.stream().filter(u -> u.kind() == PpWire.Cost.Kind.GROSS_VALUE).findFirst().orElse(null);
    }

    public double fees() {
      return units.stream().filter(u -> u.kind() == PpWire.Cost.Kind.FEE).mapToDouble(Unit::amount).sum();
    }

    /** A foreign gross unit carries the price basis in the security currency. */
    public double grossValue(String securityCurrency) {
      if (!currency.equals(securityCurrency)) {
        Unit gross = gross();
        return gross != null && gross.fx().equals(securityCurrency) ? gross.fxAmount() : 0;
      }
      double costs = units.stream().filter(u -> u.kind() != PpWire.Cost.Kind.GROSS_VALUE)
          .mapToDouble(Unit::amount).sum();
      return switch (kind) {
        case PURCHASE -> amount - costs;
        case DIVIDEND, SALE -> amount + costs;
        default -> amount;
      };
    }
  }
}
