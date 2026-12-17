package grafioschtrader.ppimport;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.GlobalConstants;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Security;
import grafioschtrader.ppimport.PpImportPlanner.Pair;
import grafioschtrader.ppimport.PpImportPlanner.Rate;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.types.PpFindingCode;

/** Resolves shared rates separately from the transaction containing the new portfolios. */
@Service
public class PpImportRates {
  @Autowired
  private CurrencypairJpaRepository repository;

  /**
   * Prepared exchange data shared by planning and validation.
   *
   * @param ids    GT currency pair ids
   * @param closes historical closes by pair and day
   */
  record Rates(Map<Pair, Integer> ids, Map<Rate, Double> closes) {
    /**
     * Compare effective rates against available GT closes once per operation and pair.
     *
     * @param planner    replayed transactions
     * @param diagnostic sink for missing rates and deviations
     */
    void check(PpImportPlanner planner, PpLedger.Diagnostic diagnostic) {
      for (var operation : planner.operations) {
        Set<Pair> checked = new HashSet<>();
        for (var leg : operation.legs()) {
          if (leg.pair() == null || leg.rate() == null || !checked.add(leg.pair())) {
            continue;
          }
          var close = closes.get(new Rate(leg.pair(), operation.source().date()));
          String source = operation.source().id() + " " + leg.pair().from() + "/" + leg.pair().to();
          if (close == null) {
            diagnostic.report(false, source, PpFindingCode.NO_CLOSE);
          } else if (close <= 0 || 100 * Math.abs(close - leg.rate())
              / close >= GlobalConstants.ACCEPTESD_PERCENTAGE_EXCHANGE_RATE_DIFF) {
            diagnostic.report(true, source, PpFindingCode.DEVIATION);
          }
        }
      }
    }
  }

  /**
   * Resolve shared currency data outside the portfolio transaction.
   *
   * @param data       source snapshot
   * @param layout     validated account mapping
   * @param tenant     tenant currency
   * @param securities mapped instruments by source UUID
   * @param dryRun     whether to prepare rates during rehearsal
   * @return pair ids and available historical prices
   * @throws grafiosch.exceptions.DataViolationException if a required pair cannot be resolved
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public Rates prepare(PpClientData data, PpLayout layout, String tenant, Map<String, Security> securities,
      boolean dryRun) {
    Set<Pair> needed = new HashSet<>();
    Set<Rate> daily = new HashSet<>(PpCurrencyCompletion.required(data, securities));
    layout.cash.forEach((id, currency) -> {
      String portfolio = layout.owners.get(id).currency();
      needed.add(new Pair(portfolio, currency));
      needed.add(new Pair(currency, portfolio));
      needed.add(new Pair(currency, tenant));
    });
    for (var b : data.bookings()) {
      switch (b.kind()) {
      case CASH_TRANSFER -> daily
          .add(new Rate(new Pair(layout.cash.get(b.account()), layout.cash.get(b.otherAccount())), b.date()));
      case PURCHASE, SALE, DIVIDEND -> include(b, b.account(), securities, layout, tenant, daily, needed);
      case INBOUND_DELIVERY, OUTBOUND_DELIVERY, SECURITY_TRANSFER -> {
        include(b, b.account().isBlank() ? layout.settlement.get(b.depot()) : b.account(), securities, layout, tenant,
            daily, needed);
        if (b.kind() == PpClientData.PpBooking.Kind.SECURITY_TRANSFER) {
          include(b, layout.settlement.get(b.otherDepot()), securities, layout, tenant, daily, needed);
        }
      }
      default -> {
      }
      }
    }
    daily.forEach(r -> needed.add(r.pair()));
    needed.removeIf(p -> p.from().equals(p.to()));
    return load(needed, daily, dryRun);
  }

  private void include(PpClientData.PpBooking b, String account, Map<String, Security> securities, PpLayout layout,
      String tenant, Set<Rate> daily, Set<Pair> needed) {
    String currency = securities.get(b.instrument()).getCurrency();
    needed.add(new Pair(currency, tenant));
    needed.add(new Pair(currency, layout.owners.get(account).currency()));
    daily.add(new Rate(new Pair(currency, layout.cash.get(account)), b.date()));
  }

  /** Read existing closes only. Analysis never creates a pair. */
  Map<Rate, Double> existing(Set<Rate> daily) {
    Map<Rate, Double> closes = new HashMap<>();
    var pairs = new HashMap<Pair, Currencypair>();
    for (var rate : daily) {
      var pair = rate.pair();
      if (!pairs.containsKey(pair))
        pairs.put(pair, repository.findByFromCurrencyAndToCurrency(pair.from(), pair.to()));
      var cp = pairs.get(pair);
      if (cp != null)
        closes.put(rate, repository.getClosePriceForDate(cp, rate.date()));
    }
    return closes;
  }

  private Rates load(Set<Pair> needed, Set<Rate> daily, boolean dryRun) {
    Map<Pair, Currencypair> resolved = new HashMap<>();
    Map<Pair, Integer> ids = new HashMap<>();
    for (var pair : needed) {
      var cp = dryRun ? repository.findOrCreateCurrencypairByFromAndToCurrency(pair.from(), pair.to(), false)
          : repository.findByFromCurrencyAndToCurrency(pair.from(), pair.to());
      if (cp == null || cp.getSLast() == null || cp.getSLast() <= 0) {
        throw PpFileReader.invalid("currencypair.no.rate");
      }
      resolved.put(pair, cp);
      ids.put(pair, cp.getIdSecuritycurrency());
    }
    Map<Rate, Double> closes = new HashMap<>();
    for (var rate : daily) {
      var cp = resolved.get(rate.pair());
      if (cp != null) {
        closes.put(rate, repository.getClosePriceForDate(cp, rate.date()));
      }
    }
    return new Rates(ids, closes);
  }
}
