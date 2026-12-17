package grafioschtrader.ppimport;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Request-local snapshot in major currencies and GT units. Empty references represent absent PP fields.
 *
 * @param version      PP file version
 * @param baseCurrency reporting currency
 * @param accounts     cash accounts
 * @param depots       securities accounts
 * @param instruments  source securities
 * @param bookings     linked operations, one per economic event
 * @param watches      watchlists
 * @param ignored      unsupported objects by category
 * @param conversions  minor currency conversions by currency
 */
public record PpClientData(int version, String baseCurrency, List<Account> accounts, List<Depot> depots,
    List<Instrument> instruments, List<PpBooking> bookings, List<Watch> watches, Map<String, Integer> ignored,
    Map<String, Integer> conversions) {

  /**
   * Cash account in the source file.
   *
   * @param id       PP UUID
   * @param name     display name
   * @param currency account currency
   * @param note     account note
   * @param retired  whether to close after the last booking
   */
  public record Account(String id, String name, String currency, String note, boolean retired) {
  }

  /**
   * Custody account.
   *
   * @param id        PP UUID
   * @param name      display name
   * @param reference reference cash account UUID
   * @param note      depot note
   * @param retired   whether to close after the last booking
   */
  public record Depot(String id, String name, String reference, String note, boolean retired) {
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
   * @param id       PP UUID
   * @param name     display name
   * @param currency quote currency
   * @param target   target currency for currency instruments
   * @param isin     international identifier
   * @param wkn      German security identifier
   * @param ticker   exchange ticker
   * @param feed     PP quote provider
   * @param retired  source retirement flag
   * @param prices   historical prices
   * @param events   corporate actions
   */
  public record Instrument(String id, String name, String currency, String target, String isin, String wkn,
      String ticker, String feed, boolean retired, List<Quote> prices, List<Event> events) {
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
