package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.ClientClock;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.dto.CustodyFeeConfig;
import grafioschtrader.dto.CustodyFeeConfig.Collection;
import grafioschtrader.dto.CustodyFeeConfig.Period;
import grafioschtrader.dto.CustodyFeeConfig.Valuation;
import grafioschtrader.dto.CustodyOpeningState;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.HistoryquotePeriod;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.StandingOrderCashaccount;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.CashaccountJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.HistoryquotePeriodJpaRepository;
import grafioschtrader.repository.SecurityaccountJpaRepository;
import grafioschtrader.repository.SimulationSourceRepository;
import grafioschtrader.repository.StandingOrderJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;

/**
 * Regenerates the custody fees of one real securities account over its whole lifetime. The fees previously generated
 * for the account, recognisable by the note marker {@value #MARKER}, are deleted, and the custody section of the
 * account's fee model is applied again day by day with {@link CustodyFeeEngine}, the calculation the simulation replay
 * uses. Real trades take the place of the replay's orders, and the positions are valued from the hold tables and the
 * stored price history.
 *
 * <p>
 * Every deletion and every booking goes through the ordinary transaction write path, so the hold tables, the overdraft
 * check and the closed period checks apply as for a transaction entered by a user. The whole run is one database
 * transaction: any refusal rolls back all of it. Commission credits are not applied, because real commissions are
 * booked as they were charged and a credit never changes the custody bill itself.
 * </p>
 */
@Service
public class CustodyFeeRegenerationService {

  private static final Logger log = LoggerFactory.getLogger(CustodyFeeRegenerationService.class);

  /** Note prefix of every generated custody fee, shared with the simulation replay. */
  public static final String MARKER = "[custody]";

  private static final String ENGINE_PREFIX = "REPLAY_CUSTODY_FAILED: ";

  private final SecurityaccountJpaRepository securityaccountJpaRepository;
  private final TenantJpaRepository tenantJpaRepository;
  private final CashaccountJpaRepository cashaccountJpaRepository;
  private final StandingOrderJpaRepository standingOrderJpaRepository;
  private final TransactionJpaRepository transactionJpaRepository;
  private final SimulationSourceRepository simulationSourceRepository;
  private final HistoryquoteJpaRepository historyquoteJpaRepository;
  private final HistoryquotePeriodJpaRepository historyquotePeriodJpaRepository;
  private final AlgoHistoricalValuationService valuationService;
  private final GlobalparametersService globalparametersService;
  private final MessageSource messageSource;

  public CustodyFeeRegenerationService(SecurityaccountJpaRepository securityaccountJpaRepository,
      TenantJpaRepository tenantJpaRepository, CashaccountJpaRepository cashaccountJpaRepository,
      StandingOrderJpaRepository standingOrderJpaRepository, TransactionJpaRepository transactionJpaRepository,
      SimulationSourceRepository simulationSourceRepository, HistoryquoteJpaRepository historyquoteJpaRepository,
      HistoryquotePeriodJpaRepository historyquotePeriodJpaRepository, AlgoHistoricalValuationService valuationService,
      GlobalparametersService globalparametersService, MessageSource messageSource) {
    this.securityaccountJpaRepository = securityaccountJpaRepository;
    this.tenantJpaRepository = tenantJpaRepository;
    this.cashaccountJpaRepository = cashaccountJpaRepository;
    this.standingOrderJpaRepository = standingOrderJpaRepository;
    this.transactionJpaRepository = transactionJpaRepository;
    this.simulationSourceRepository = simulationSourceRepository;
    this.historyquoteJpaRepository = historyquoteJpaRepository;
    this.historyquotePeriodJpaRepository = historyquotePeriodJpaRepository;
    this.valuationService = valuationService;
    this.globalparametersService = globalparametersService;
    this.messageSource = messageSource;
  }

  /**
   * Outcome of one run.
   *
   * @param deleted number of previously generated fees that were deleted
   * @param booked  number of fees booked by this run
   * @param from    first fee day considered, null when the account has no custody period to compute
   * @param to      last fee day considered, null when the account has no custody period to compute
   */
  public record Result(int deleted, int booked, LocalDate from, LocalDate to) {
  }

  /**
   * Deletes the generated custody fees of a securities account and books them again from its fee model.
   *
   * @param idSecurityaccount the securities account, of any tenant
   * @return what the run deleted and booked
   * @throws IllegalArgumentException with a readable reason when a precondition fails or a fee cannot be computed or
   *                                  booked; the database transaction is rolled back
   */
  @Transactional
  public Result regenerate(Integer idSecurityaccount) {
    try {
      Result result = new Run(idSecurityaccount).execute();
      log.info("Custody fees of securities account {} regenerated: {}", idSecurityaccount, result);
      return result;
    } catch (DataViolationException e) {
      throw new IllegalArgumentException(describe(e), e);
    }
  }

  private String describe(DataViolationException e) {
    return e.getDataViolation().stream()
        .map(v -> messageSource.getMessage(v.getMessageKey(), v.getData(), v.getMessageKey(), Locale.ENGLISH))
        .collect(Collectors.joining(", "));
  }

  private static String reason(Exception e) {
    String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    return message.startsWith(ENGINE_PREFIX) ? message.substring(ENGINE_PREFIX.length()) : message;
  }

  /** Per-run state; the service itself is shared and keeps nothing between runs. */
  private final class Run {
    private final Securityaccount account;
    private final Integer idTenant;
    private final Map<Integer, NavigableMap<LocalDate, Double>> dailyCloses = new HashMap<>();
    private final Map<Integer, List<HistoryquotePeriod>> periodCloses = new HashMap<>();
    private final AlgoHistoricalValuationService.ClosingPrices market = this::close;
    private final Map<Integer, Security> securities = new LinkedHashMap<>();
    private final Map<LocalDate, List<Transaction>> tradesByDate = new TreeMap<>();
    private Map<LocalDate, AlgoHistoricalValuationService.Snapshot> block = Map.of();
    private CustodyFeeEngine engine;
    private Cashaccount cash;
    private LocalDate opening;
    private LocalDate end;
    private int booked;

    Run(Integer idSecurityaccount) {
      account = securityaccountJpaRepository.findById(idSecurityaccount)
          .orElseThrow(() -> new IllegalArgumentException("Securities account " + idSecurityaccount + " not found"));
      idTenant = account.getIdTenant();
    }

    Result execute() {
      Tenant tenant = tenantJpaRepository.findById(idTenant).orElseThrow();
      if (tenant.getTenantKindType() == TenantKindType.SIMULATION_COPY)
        throw fail("The tenant is a simulation copy; its custody fees come from the replay");
      CustodyFeeConfig config = custodyConfig();
      LocalDate start = start(config);
      opening = start.minusDays(1);
      LocalDate yesterday = ClientClock.today().minusDays(1);
      end = account.getActiveToDate() != null && account.getActiveToDate().isBefore(yesterday)
          ? account.getActiveToDate()
          : yesterday;
      checkClosedPeriod(tenant, start);
      boolean computes = end.isAfter(opening) && prepareEngine(config);
      int deleted = deleteGeneratedFees();
      if (computes)
        runDays();
      return computes ? new Result(deleted, booked, start, end) : new Result(deleted, 0, null, null);
    }

    private CustodyFeeConfig custodyConfig() {
      CustodyFeeConfig config;
      try {
        config = CustodyFeeEngine.parse(FeeModelResolver.resolve(account).commissionYaml());
      } catch (IllegalArgumentException e) {
        throw fail(reason(e));
      }
      if (config == null)
        throw fail("The fee model of the securities account has no custody section");
      return config;
    }

    /** Reads the ledger once and returns the later of the first transaction day and the first custody tariff. */
    private LocalDate start(CustodyFeeConfig config) {
      LocalDate firstDay = null;
      for (Transaction t : simulationSourceRepository.transactions(idTenant, ClientClock.today())) {
        if (t.getSecurity() != null)
          securities.put(t.getSecurity().getId(), t.getSecurity());
        if (!account.getId().equals(t.getIdSecurityaccount()) || isGeneratedFee(t))
          continue;
        if (firstDay == null)
          firstDay = t.getTransactionDate();
        if (t.getTransactionType() == TransactionType.ACCUMULATE || t.getTransactionType() == TransactionType.REDUCE)
          tradesByDate.computeIfAbsent(t.getTransactionDate(), _ -> new ArrayList<>()).add(t);
      }
      if (firstDay == null)
        throw fail("The securities account has no transactions");
      LocalDate modelStart = config.periods().stream().map(p -> LocalDate.parse(p.validFrom()))
          .min(LocalDate::compareTo).orElseThrow();
      return modelStart.isAfter(firstDay) ? modelStart : firstDay;
    }

    private boolean isGeneratedFee(Transaction t) {
      return t.getTransactionType() == TransactionType.FEE && t.getNote() != null && t.getNote().startsWith(MARKER);
    }

    private void checkClosedPeriod(Tenant tenant, LocalDate start) {
      LocalDate closedUntil = account.getPortfolio().getClosedUntil() != null ? account.getPortfolio().getClosedUntil()
          : tenant.getClosedUntil();
      if (closedUntil != null && !start.isAfter(closedUntil))
        throw fail("The period starting " + start + " lies partly in the closed period up to " + closedUntil
            + "; clear the closed period first");
    }

    /**
     * Builds the engine and finds the settlement account. Returns false when every tariff of the period is zero, so
     * that no fee can arise and no settlement account is needed.
     */
    private boolean prepareEngine(CustodyFeeConfig config) {
      try {
        engine = new CustodyFeeEngine(config, opening, end,
            AlgoReplayCustodyService.withDefaults((CustodyOpeningState) null));
        if (end.equals(account.getActiveToDate()))
          engine.validateClosing(end);
      } catch (IllegalArgumentException e) {
        throw fail(reason(e));
      }
      if (!engine.requiresSettlement())
        return false;
      String currency = engine.currency(opening.plusDays(1));
      List<Cashaccount> candidates = AlgoReplayCustodyService.settlementCandidates(account,
          cashaccountJpaRepository.findByPortfolio_IdPortfolio(account.getPortfolio().getIdPortfolio()), null, currency,
          end);
      if (candidates.size() != 1)
        throw fail("Exactly one active cash account in " + currency
            + " of the same portfolio must settle the fees; assign the intended one to the securities account");
      cash = candidates.getFirst();
      checkStandingOrderOverlap();
      return true;
    }

    private void checkStandingOrderOverlap() {
      LocalDate today = ClientClock.today();
      boolean overlap = standingOrderJpaRepository.findByIdTenant(idTenant).stream()
          .filter(StandingOrderCashaccount.class::isInstance)
          .anyMatch(o -> o.getTransactionType() == TransactionType.FEE
              && cash.getId().equals(o.getCashaccount().getId()) && o.getNote() != null && o.getNote().contains(MARKER)
              && (o.getValidTo() == null || !o.getValidTo().isBefore(today)));
      if (overlap)
        throw fail("An active standing order tagged " + MARKER + " already books fees to " + cash.getName());
    }

    private int deleteGeneratedFees() {
      List<Transaction> fees = transactionJpaRepository.findGeneratedCustodyFees(idTenant, account.getId());
      for (Transaction fee : fees) {
        transactionJpaRepository.checkNotInClosedPeriod(fee);
        transactionJpaRepository.deleteSingleDoubleTransactionOfTenant(idTenant, fee.getIdTransaction());
      }
      return fees.size();
    }

    /** Mirrors the order of {@code AlgoReplayCustodyService.Session.process}, with real trades for the orders. */
    private void runDays() {
      carryIn();
      for (LocalDate date = opening.plusDays(1); !date.isAfter(end); date = date.plusDays(1)) {
        try {
          processDay(date);
        } catch (RunFailure e) {
          throw e;
        } catch (IllegalArgumentException | DataViolationException e) {
          String text = e instanceof DataViolationException dve ? describe(dve) : reason(e);
          throw fail(date + ": " + text);
        }
      }
    }

    private void processDay(LocalDate date) {
      if (!engine.settledOn(date) && engine.bills(date, true))
        settle(date, false);
      for (Transaction t : tradesByDate.getOrDefault(date, List.of()))
        engine.traded(date, "T:" + t.getIdTransaction(), tradeVariables(t.getSecurity()));
      boolean closing = isClosing(date);
      if (engine.settledOn(date))
        return;
      if (engine.observes(date) || closing) {
        if (engine.period(date).valuation() == Valuation.NONE)
          engine.observe(date, List.of());
        else
          engine.observe(date, holdings(snapshot(date), date, true), closing);
      }
      if (engine.bills(date, false) || closing)
        settle(date, closing);
    }

    private boolean isClosing(LocalDate date) {
      return date.equals(account.getActiveToDate()) && engine.period(date).collection() == Collection.END;
    }

    /**
     * Hands the engine the positions held at the opening and the trades of the opening cycle. This matters only when
     * the first custody tariff starts after the first transaction of the account.
     */
    private void carryIn() {
      Period first = engine.period(opening.plusDays(1));
      if (first.valuation() == Valuation.NONE)
        return;
      LocalDate cycleStart = CustodyFeeEngine.cycleStart(first, opening.plusDays(1));
      boolean heldBefore = tradesByDate.keySet().stream().anyMatch(d -> !d.isAfter(opening));
      engine.carryIn(heldBefore ? holdings(series(List.of(opening)).get(opening), opening, false) : List.of());
      tradesByDate.forEach((date, trades) -> {
        if (!date.isBefore(cycleStart) && !date.isAfter(opening))
          trades.forEach(t -> engine.traded(date, "T:" + t.getIdTransaction(), tradeVariables(t.getSecurity())));
      });
    }

    /**
     * Valuation of an observation day. The observation days up to the end of the billing cycle are valued in one
     * series, and the previous block is dropped, so memory stays bounded over a long history.
     */
    private AlgoHistoricalValuationService.Snapshot snapshot(LocalDate date) {
      AlgoHistoricalValuationService.Snapshot snapshot = block.get(date);
      if (snapshot != null)
        return snapshot;
      Period p = engine.period(date);
      LocalDate cycleEnd = CustodyFeeEngine.cycleStart(p, date).plusMonths(p.billingMonths()).minusDays(1);
      LocalDate blockEnd = cycleEnd.isAfter(end) ? end : cycleEnd;
      List<LocalDate> dates = new ArrayList<>();
      dates.add(date);
      for (LocalDate d = date.plusDays(1); !d.isAfter(blockEnd); d = d.plusDays(1))
        if (engine.period(d).valuation() != Valuation.NONE && (engine.observes(d) || isClosing(d)))
          dates.add(d);
      block = series(dates);
      return block.get(date);
    }

    private Map<LocalDate, AlgoHistoricalValuationService.Snapshot> series(List<LocalDate> dates) {
      Map<LocalDate, AlgoHistoricalValuationService.Snapshot> result = valuationService.valueSeries(idTenant, dates,
          market, securities);
      result.forEach((date, snapshot) -> {
        if (!snapshot.errors().isEmpty())
          throw fail(date + ": missing valuation " + snapshot.errors());
      });
      return result;
    }

    /** Positions of the account; unvalued holdings (value 0) serve only to identify their exchanges. */
    private List<CustodyFeeEngine.Holding> holdings(AlgoHistoricalValuationService.Snapshot snapshot, LocalDate date,
        boolean valued) {
      double feeRate = valued ? rate(snapshot, engine.currency(date), date) : 1;
      return snapshot.positions().stream().filter(p -> account.getId().equals(p.idSecurityaccount())).map(p -> {
        Security security = p.security();
        double value = valued ? Math.abs(p.closingValue()) * rate(snapshot, security.getCurrency(), date) / feeRate : 0;
        Map<String, Object> v = tradeVariables(security);
        return new CustodyFeeEngine.Holding(value, (String) v.get("instrument"), (String) v.get("assetclass"),
            (String) v.get("isin"), security.getCurrency(), (String) v.get("mic"));
      }).toList();
    }

    /** Instrument variables as {@code AlgoReplayInputs} freezes them, with an empty string for a missing value. */
    private Map<String, Object> tradeVariables(Security security) {
      var asset = security.getAssetClass();
      var exchange = security.getStockexchange();
      return Map.of("instrument",
          asset == null || asset.getSpecialInvestmentInstrument() == null ? ""
              : asset.getSpecialInvestmentInstrument().name(),
          "assetclass", asset == null || asset.getCategoryType() == null ? "" : asset.getCategoryType().name(), "isin",
          security.getIsin() == null ? "" : security.getIsin(), "currency", security.getCurrency(), "mic",
          exchange == null || exchange.getMic() == null ? "" : exchange.getMic());
    }

    private double rate(AlgoHistoricalValuationService.Snapshot snapshot, String currency, LocalDate date) {
      Double value = snapshot.fx().get(currency);
      if (value == null || !Double.isFinite(value) || value <= 0)
        throw fail(date + ": missing exchange rate for " + currency);
      return value;
    }

    private void settle(LocalDate date, boolean closing) {
      String currency = engine.currency(date);
      CustodyFeeEngine.Bill bill = engine.bill(date, globalparametersService.getPrecisionForCurrency(currency),
          closing);
      if (bill.total() > 0) {
        Transaction fee = new Transaction();
        fee.setIdTenant(idTenant);
        fee.setCashaccount(cash);
        fee.setIdSecurityaccount(account.getId());
        fee.setTransactionType(TransactionType.FEE);
        fee.setTransactionTime(date.atTime(engine.period(date).collection() == Collection.START ? 0 : 23, 0));
        // FEE write requests carry a positive expense; the repository stores its negative cash impact.
        fee.setCashaccountAmount(bill.total());
        fee.setNote(MARKER + " " + account.getName());
        try {
          transactionJpaRepository.saveOnlyAttributes(fee, null, Set.of());
        } catch (RuntimeException e) {
          throw e;
        } catch (Exception e) {
          // The repository interface declares Exception; the transaction write path itself throws unchecked only.
          throw new IllegalArgumentException(reason(e), e);
        }
        booked++;
      }
      engine.settled(bill);
    }

    /** Close of a security or currency pair on or before the day: daily quotes first, then a period price. */
    private Double close(Integer idSecuritycurrency, LocalDate asOf) {
      var entry = dailyCloses.computeIfAbsent(idSecuritycurrency, id -> {
        NavigableMap<LocalDate, Double> closes = new TreeMap<>();
        historyquoteJpaRepository.findByIdSecuritycurrencyOrderByDateAsc(id)
            .forEach(h -> closes.put(h.getDate(), h.getClose()));
        return closes;
      }).floorEntry(asOf);
      if (entry != null)
        return entry.getValue();
      return periodCloses
          .computeIfAbsent(idSecuritycurrency, historyquotePeriodJpaRepository::findByIdSecuritycurrencyOrderByFromDate)
          .stream()
          .filter(p -> !asOf.isBefore(p.getFromDate()) && (p.getToDate() == null || !asOf.isAfter(p.getToDate())))
          .map(HistoryquotePeriod::getPrice).findFirst().orElse(null);
    }

    private RunFailure fail(String message) {
      return new RunFailure(account.getName() + ": " + message);
    }
  }

  /** A refusal that already carries its full reason, so it is not wrapped a second time. */
  private static final class RunFailure extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    RunFailure(String message) {
      super(message);
    }
  }
}
