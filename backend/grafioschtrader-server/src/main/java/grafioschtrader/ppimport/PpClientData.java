package grafioschtrader.ppimport;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import grafioschtrader.types.PpFindingCode;

/**
 * Request-local snapshot in major currencies and GT units. Empty references represent absent source fields.
 *
 * @param version      source format version
 * @param baseCurrency reporting currency
 * @param accounts     cash accounts
 * @param depots       securities accounts
 * @param instruments  source securities
 * @param bookings     linked operations, one per economic event
 * @param watches      watchlists
 * @param ignored      unsupported objects by category
 * @param conversions  minor currency conversions by currency
 * @param fundCash     generate deposits to cover shortfalls and reconcile balances
 * @param balances     dated account statements
 * @param rejections   rows that block import
 * @param notePrefix   source abbreviation for generated transaction notes
 * @param pending      bookings awaiting market data
 * @param platforms    platform labels keyed by account
 * @param notices      non-blocking diagnostics from the reader
 * @param zone         zone used to interpret instants, empty for local timestamps
 * @param sourceTypes  original activity labels where different from model kinds
 */
public record PpClientData(int version, String baseCurrency, List<Account> accounts, List<Depot> depots,
    List<Instrument> instruments, List<PpBooking> bookings, List<Watch> watches, Map<String, Integer> ignored,
    Map<String, Integer> conversions, boolean fundCash, List<Balance> balances, List<Rejection> rejections,
    String notePrefix, Set<String> pending, Map<String, String> platforms, List<Notice> notices, String zone,
    Map<PpBooking.Kind, String> sourceTypes) {

  /** Defaults for sources that already contain a complete cash ledger. */
  public PpClientData(int version, String baseCurrency, List<Account> accounts, List<Depot> depots,
      List<Instrument> instruments, List<PpBooking> bookings, List<Watch> watches, Map<String, Integer> ignored,
      Map<String, Integer> conversions) {
    this(version, baseCurrency, accounts, depots, instruments, bookings, watches, ignored, conversions, false,
        List.of(), List.of(), "PP", Set.of(), Map.of(), List.of(), "", Map.of());
  }

  PpClientData withBookings(List<PpBooking> items, Set<String> open) {
    return new PpClientData(version, baseCurrency, accounts, depots, instruments, items, watches, ignored, conversions,
        fundCash, balances, rejections, notePrefix, open, platforms, notices, zone, sourceTypes);
  }

  PpClientData withInstruments(List<Instrument> items) {
    return new PpClientData(version, baseCurrency, accounts, depots, items, bookings, watches, ignored, conversions,
        fundCash, balances, rejections, notePrefix, pending, platforms, notices, zone, sourceTypes);
  }

  public record Balance(String account, LocalDate date, double value, String note) {
  }

  public record Rejection(PpFindingCode code, String subject) {
  }

  public record Notice(PpFindingCode code, String subject) {
  }

  String sourceType(PpBooking b) {
    return sourceTypes.getOrDefault(b.kind(), b.kind().name());
  }

  /**
   * Cash account in the source file.
   *
   * @param id       PP UUID
   * @param name     display name
   * @param currency account currency
   * @param note     account note
   * @param retired  whether to close after the last booking
   * @param group    source portfolio that keeps the account in one proposal, null when the references decide
   */
  public record Account(String id, String name, String currency, String note, boolean retired, String group) {
    public Account(String id, String name, String currency, String note, boolean retired) {
      this(id, name, currency, note, retired, null);
    }
  }

  /**
   * Custody account.
   *
   * @param id        PP UUID
   * @param name      display name
   * @param reference reference cash account UUID
   * @param note      depot note
   * @param retired   whether to close after the last booking
   * @param group     source portfolio that keeps the depot in one proposal, null when the references decide
   */
  public record Depot(String id, String name, String reference, String note, boolean retired, String group) {
    public Depot(String id, String name, String reference, String note, boolean retired) {
      this(id, name, reference, note, retired, null);
    }
  }

  /**
   * Source watchlist before mapping.
   *
   * @param name    display name
   * @param members security UUIDs in source order
   */
  public record Watch(String name, List<String> members) {
  }

  /**
   * Unadjusted historical security price.
   *
   * @param date  price date
   * @param close close in major units
   */
  public record Quote(LocalDate date, double close) {
  }

  /**
   * Corporate action reported by PP.
   *
   * @param kind    source event type
   * @param date    effective date
   * @param details original event description
   */
  public record Event(Event.Kind kind, LocalDate date, String details) {
    public enum Kind {
      STOCK_SPLIT, NOTE, DIVIDEND_PAYMENT
    }
  }

  /**
   * Security metadata and market history.
   *
   * @param id           PP UUID
   * @param name         display name
   * @param currency     quote currency
   * @param target       target currency for currency instruments
   * @param isin         international identifier
   * @param wkn          German security identifier
   * @param ticker       exchange ticker
   * @param feed         PP quote provider
   * @param retired      source retirement flag
   * @param prices       historical prices
   * @param events       corporate actions
   * @param connectorId  matching GT feed, empty when unknown
   * @param noProposal   require a manual choice even if a ticker happens to match
   * @param currencyOpen the source does not state the quote currency, so the mapped security decides it
   * @param exchange     trading venue named by the source, empty when unknown
   */
  public record Instrument(String id, String name, String currency, String target, String isin, String wkn,
      String ticker, String feed, boolean retired, List<Quote> prices, List<Event> events, String connectorId,
      boolean noProposal, boolean currencyOpen, String exchange) {
    public Instrument(String id, String name, String currency, String target, String isin, String wkn, String ticker,
        String feed, boolean retired, List<Quote> prices, List<Event> events) {
      this(id, name, currency, target, isin, wkn, ticker, feed, retired, prices, events, "", false);
    }

    public Instrument(String id, String name, String currency, String target, String isin, String wkn, String ticker,
        String feed, boolean retired, List<Quote> prices, List<Event> events, String connectorId, boolean noProposal) {
      this(id, name, currency, target, isin, wkn, ticker, feed, retired, prices, events, connectorId, noProposal, false,
          "");
    }

    /**
     * Fix an open quote currency to that of the mapped security.
     *
     * @param mapped currency of the GT security
     * @return this instrument when its currency is stated or already equal
     */
    Instrument withCurrency(String mapped) {
      return currency.equals(mapped) ? this
          : new Instrument(id, name, mapped, target, isin, wkn, ticker, feed, retired, prices, events, connectorId,
              noProposal, currencyOpen, exchange);
    }
  }

  /**
   * Monetary component of a booking.
   *
   * @param kind     fee, tax or gross value
   * @param amount   value in booking currency
   * @param currency booking currency
   * @param fxAmount foreign value if provided
   * @param fx       foreign currency or empty
   * @param rate     exchange rate supplied by PP
   */
  public record Unit(Unit.Kind kind, double amount, String currency, double fxAmount, String fx, double rate) {
    public enum Kind {
      GROSS_VALUE, TAX, FEE
    }
  }

  /**
   * One operation after matching cash and custody sides.
   *
   * @param id           source UUID
   * @param kind         PP transaction type
   * @param account      cash account UUID
   * @param depot        custody account UUID
   * @param otherAccount destination cash account UUID
   * @param otherDepot   destination depot UUID
   * @param time         local transaction timestamp
   * @param exDate       ex-dividend date or null
   * @param currency     booking currency
   * @param amount       settled amount including costs
   * @param shares       source quantity
   * @param note         source note
   * @param instrument   security UUID
   * @param units        monetary components
   * @param targetAmount linked transfer credit or null
   */
  public record PpBooking(String id, PpBooking.Kind kind, String account, String depot, String otherAccount,
      String otherDepot, LocalDateTime time, LocalDate exDate, String currency, double amount, double shares,
      String note, String instrument, List<Unit> units, Double targetAmount) {
    public enum Kind {
      PURCHASE, SALE, INBOUND_DELIVERY, OUTBOUND_DELIVERY, SECURITY_TRANSFER, CASH_TRANSFER, DEPOSIT, REMOVAL, DIVIDEND,
      INTEREST, INTEREST_CHARGE, TAX, TAX_REFUND, FEE, FEE_REFUND
    }

    /**
     * Extract the calendar date without a time zone conversion.
     *
     * @return local booking day
     */
    public LocalDate date() {
      return time.toLocalDate();
    }

    /**
     * Find the explicit FX basis.
     *
     * @return gross component or null if absent
     */
    public Unit gross() {
      return units.stream().filter(u -> u.kind() == Unit.Kind.GROSS_VALUE).findFirst().orElse(null);
    }

    /**
     * Total all fees on this operation.
     *
     * @return fees in booking currency
     */
    public double fees() {
      return units.stream().filter(u -> u.kind() == Unit.Kind.FEE).mapToDouble(Unit::amount).sum();
    }

    /** @return whether amount per share represents a trade price usable as evidence of a split */
    public boolean hasTradePrice() {
      return shares > 0 && switch (kind) {
      case PURCHASE, SALE, INBOUND_DELIVERY, OUTBOUND_DELIVERY -> true;
      default -> false;
      };
    }

    /**
     * Recover the value before fees and taxes, preferring the PP foreign gross unit for FX trades.
     *
     * @param securityCurrency quote currency of the mapped security
     * @return gross amount in quote currency or zero if the required foreign value is absent
     */
    public double grossValue(String securityCurrency) {
      if (!currency.equals(securityCurrency)) {
        Unit gross = gross();
        return gross != null && gross.fx().equals(securityCurrency) ? gross.fxAmount() : 0;
      }
      double costs = units.stream().filter(u -> u.kind() != Unit.Kind.GROSS_VALUE).mapToDouble(Unit::amount).sum();
      return switch (kind) {
      // PP PortfolioTransaction.getGrossValueAmount treats deliveries like buys and sells.
      case PURCHASE, INBOUND_DELIVERY -> amount - costs;
      case DIVIDEND, SALE, OUTBOUND_DELIVERY -> amount + costs;
      default -> amount;
      };
    }
  }
}
