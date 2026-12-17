package grafioschtrader.ppimport;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.protobuf.InvalidProtocolBufferException;

import grafioschtrader.common.MinorCurrencyUnit;
import grafioschtrader.ppimport.PpClientData.*;
import grafioschtrader.ppimport.PpWire.Entry;
import grafioschtrader.ppimport.PpWire.PClient;

/** Converts one file, keeping conversion counts local to that file. */
public final class PpModelConverter {
  private final Map<String, Integer> conversions = new HashMap<>();

  /**
   * Normalize currencies, scaled numbers and linked bookings.
   *
   * @param client decoded PP client
   * @return snapshot with monetary values in major units
   * @throws grafiosch.exceptions.DataViolationException for malformed source references
   */
  public static PpClientData convert(PClient client) {
    try {
      return new PpModelConverter().snapshot(client);
    } catch (DateTimeException | InvalidProtocolBufferException | ArithmeticException | IllegalArgumentException _) {
      throw PpFileReader.invalid("unknown.format");
    }
  }

  private PpClientData snapshot(PClient client) throws InvalidProtocolBufferException {
    var accounts = client.getCashList().stream()
        .map(a -> new Account(a.getId(), a.getName(), currency(a.getCurrency()), a.getNote(), a.getRetired())).toList();
    var depots = client.getDepotsList().stream()
        .map(d -> new Depot(d.getId(), d.getName(), d.getReference(), d.getNote(), d.getRetired())).toList();
    var instruments = client.getInstrumentsList().stream().map(this::instrument).toList();
    var watches = client.getWatchesList().stream().map(w -> new Watch(w.getName(), List.copyOf(w.getMembersList())))
        .toList();
    return new PpClientData(client.getVersion(), currency(client.getBase()), accounts, depots, instruments,
        bookings(client), watches, ignored(client), Map.copyOf(conversions));
  }

  private Map<String, Integer> ignored(PClient client) throws InvalidProtocolBufferException {
    var settings = client.getSettings();
    int attributes = settings.getAttributesCount()
        + client.getCashList().stream().mapToInt(PpWire.Cash::getAttributesCount).sum()
        + client.getDepotsList().stream().mapToInt(PpWire.Depot::getAttributesCount).sum()
        + client.getInstrumentsList().stream().mapToInt(PpWire.Instrument::getAttributesCount).sum();
    int rates = 0;
    for (var ext : client.getExtensionsList()) {
      if (ext.getUrl().endsWith("PECBData")) {
        rates += PpWire.Rates.parseFrom(ext.getPayload()).getSeriesCount();
      }
    }
    return Map.of("plans", client.getPlansCount(), "taxonomies", client.getTaxonomiesCount(), "dashboards",
        client.getDashboardsCount(), "settings", client.getPropertiesCount() + settings.getConfigsCount(), "bookmarks",
        settings.getBookmarksCount(), "attributes", attributes, "rates", rates);
  }

  private Instrument instrument(PpWire.Instrument s) {
    var prices = s.getPricesList().stream()
        .map(p -> new Quote(LocalDate.ofEpochDay(p.getDay()), major(p.getClose() / 1e8, s.getCurrency()))).toList();
    var events = s.getEventsList().stream()
        .map(e -> new Event(Event.Kind.valueOf(e.getKind().name()), LocalDate.ofEpochDay(e.getDay()), e.getDetails()))
        .toList();
    return new Instrument(s.getId(), s.getName(), currency(s.getCurrency()), currency(s.getTarget()), s.getIsin(),
        s.getWkn(), s.getTicker(), s.getFeed(), s.getRetired(), prices, events);
  }

  private List<PpBooking> bookings(PClient client) {
    var remaining = new LinkedHashMap<String, Entry>();
    for (Entry entry : client.getEntriesList()) {
      if (entry.getId().isBlank() || remaining.put(entry.getId(), entry) != null
          || entry.getKind() == Entry.Kind.UNRECOGNIZED) {
        throw PpFileReader.invalid("unknown.format");
      }
    }
    var result = new ArrayList<PpBooking>();
    while (!remaining.isEmpty()) {
      Entry first = remaining.pollFirstEntry().getValue();
      Entry linked = remaining.remove(first.getLink());
      if (linked != null && first.getDepot().isEmpty() && !linked.getDepot().isEmpty()) {
        result.add(booking(linked, first));
      } else {
        result.add(booking(first, linked));
      }
    }
    return List.copyOf(result);
  }

  private PpBooking booking(Entry e, Entry linked) {
    Entry other = linked == null ? Entry.getDefaultInstance() : linked;
    var units = (e.getCostsCount() > 0 ? e : other).getCostsList().stream().map(this::unit).toList();
    var time = LocalDateTime.ofEpochSecond(e.getDate().getSeconds(), e.getDate().getNanos(), ZoneOffset.UTC);
    var ex = e.hasEx() ? LocalDate.ofEpochDay(e.getEx().getDay()) : null;
    boolean cashTransfer = e.getKind() == Entry.Kind.CASH_TRANSFER;
    return new PpBooking(e.getId(), PpBooking.Kind.valueOf(e.getKind().name()),
        fallback(e.getAccount(), other.getAccount()), e.getDepot(),
        fallback(e.getOtherAccount(), cashTransfer ? other.getAccount() : ""),
        fallback(e.getOtherDepot(), other.getDepot()), time, ex, currency(e.getCurrency()),
        major(e.getAmount() / 100d, e.getCurrency()), e.getShares() / 1e8, e.getNote(),
        fallback(e.getInstrument(), other.getInstrument()), units,
        cashTransfer && linked != null ? major(other.getAmount() / 100d, other.getCurrency()) : null);
  }

  private Unit unit(PpWire.Cost u) {
    var value = u.getRate();
    double rate = value.getUnscaled().isEmpty() ? 0
        : new BigDecimal(new BigInteger(value.getUnscaled().toByteArray()), value.getScale()).doubleValue();
    return new Unit(Unit.Kind.valueOf(u.getKind().name()), major(u.getAmount() / 100d, u.getCurrency()),
        currency(u.getCurrency()), major(u.getForeign() / 100d, u.getFx()), currency(u.getFx()), rate);
  }

  private static String fallback(String value, String alternative) {
    return value.isEmpty() ? alternative : value;
  }

  private String currency(String code) {
    if (!MinorCurrencyUnit.isMinorUnit(code)) {
      return code;
    }
    String major = MinorCurrencyUnit.getMajorCurrency(code);
    conversions.merge(code + " → " + major, 1, Integer::sum);
    return major;
  }

  private static double major(double amount, String code) {
    return MinorCurrencyUnit.isMinorUnit(code) ? amount / MinorCurrencyUnit.MINOR_TO_MAJOR_DIVIDER : amount;
  }
}
