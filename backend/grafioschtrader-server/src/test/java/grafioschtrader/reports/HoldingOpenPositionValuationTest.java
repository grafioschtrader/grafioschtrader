package grafioschtrader.reports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import grafioschtrader.config.NegativeIdNumberCreater;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.Transaction;
import grafioschtrader.instrument.CostBasisMethods;
import grafioschtrader.instrument.SecurityCalcService;
import grafioschtrader.reports.HoldingOpenPositionValuation.Group;
import grafioschtrader.reports.HoldingOpenPositionValuation.OpenValue;
import grafioschtrader.reports.HoldingOpenPositionValuation.Request;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityaccountJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.TradingDaysPlusJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.CostBasisMethodService;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CostBasisMethod;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TransactionType;

/**
 * Open gain or loss of the dashboard movers, calculated by the real position calculation on constructed transactions.
 * Only the repositories are replaced; the expected figures are worked out by hand from the transactions, so a wrong
 * cost pool, a cost in the margin entry or a transaction after the valuation date shows as a wrong number.
 */
@DisplayName("Open position of the dashboard movers")
class HoldingOpenPositionValuationTest {

  private static final double EXACT = 1e-9;
  private static final int TENANT = 1;
  private static final int SECURITY = 7;
  private static final int PORTFOLIO_A = 1;
  private static final int PORTFOLIO_B = 2;
  private static final int DEPOT_X = 11;
  private static final int DEPOT_Y = 12;
  private static final int DEPOT_Z = 13;

  private final List<Transaction> transactions = new ArrayList<>();
  private final List<Object[]> foreignRates = new ArrayList<>();
  private HoldingOpenPositionValuation valuation;
  private Tenant tenant;
  private int nextId;

  @BeforeEach
  void setUp() {
    SecurityCalcService securityCalcService = new SecurityCalcService();
    GlobalparametersService globalparameters = mock(GlobalparametersService.class);
    when(globalparameters.getCurrencyPrecision()).thenReturn(Map.of("CHF", 2, "USD", 2));
    ReflectionTestUtils.setField(securityCalcService, "negativeIdNumberCreater", new NegativeIdNumberCreater());
    ReflectionTestUtils.setField(securityCalcService, "globalparametersService", globalparameters);

    tenant = mock(Tenant.class);
    when(tenant.getIdTenant()).thenReturn(TENANT);
    when(tenant.getCurrency()).thenReturn("CHF");

    TransactionJpaRepository transactionRepository = mock(TransactionJpaRepository.class);
    when(transactionRepository.findByIdTenantAndSecurities(eq(TENANT), anyCollection())).thenReturn(transactions);
    SecurityaccountJpaRepository securityaccountRepository = mock(SecurityaccountJpaRepository.class);
    when(securityaccountRepository.getIdSecurityaccountAndIdPortfolioByIdTenant(TENANT))
        .thenReturn(List.of(new Object[] { DEPOT_X, PORTFOLIO_A }, new Object[] { DEPOT_Y, PORTFOLIO_A },
            new Object[] { DEPOT_Z, PORTFOLIO_B }));
    SecuritysplitJpaRepository splitRepository = mock(SecuritysplitJpaRepository.class);
    when(splitRepository.getSecuritysplitMapByIdTenant(TENANT)).thenReturn(Map.of());
    HistoryquoteJpaRepository historyquoteRepository = mock(HistoryquoteJpaRepository.class);
    when(historyquoteRepository.getHistoryquotesForAllForeignTransactionsByIdTenant(TENANT)).thenReturn(foreignRates);
    Currencypair usdChf = new Currencypair("USD", "CHF");
    usdChf.setIdSecuritycurrency(99);
    usdChf.setSLast(0.9);
    CurrencypairJpaRepository currencypairRepository = mock(CurrencypairJpaRepository.class);
    when(currencypairRepository.getAllCurrencypairsByTenantInPortfolioAndAccounts(TENANT)).thenReturn(List.of(usdChf));
    CostBasisMethodService costBasisMethodService = mock(CostBasisMethodService.class);
    when(costBasisMethodService.forTenant(TENANT)).thenReturn(CostBasisMethods.all(CostBasisMethod.AVERAGE_COST));

    valuation = new HoldingOpenPositionValuation(securityCalcService, transactionRepository, securityaccountRepository,
        splitRepository, historyquoteRepository, currencypairRepository, mock(TradingDaysPlusJpaRepository.class),
        costBasisMethodService);
    nextId = 1;
  }

  @Test
  @DisplayName("Gold ETF bought for CHF 1 100, valued at 100: -100 and -9.09 %")
  void directInvestmentBelowCost() {
    Security etf = direct("CHF");
    trade(etf, DEPOT_X, TransactionType.ACCUMULATE, 10, 110, null, 1);
    OpenValue open = value(new Request(new Group(SECURITY, null), day(5), 100, 1, 10, false));
    assertOpen(open, -100, 1100);
  }

  @Test
  @DisplayName("Purchase cost belongs to the cost basis: -10 and -0.99 %")
  void directInvestmentWithFee() {
    Security stock = direct("CHF");
    trade(stock, DEPOT_X, TransactionType.ACCUMULATE, 10, 100, 10.0, 1);
    assertOpen(value(new Request(new Group(SECURITY, null), day(5), 100, 1, 10, false)), -10, 1010);
  }

  @Test
  @DisplayName("Two depots of one portfolio share one average cost pool, the depot of another portfolio stays out")
  void averageCostPoolAcrossDepots() {
    Security stock = direct("CHF");
    trade(stock, DEPOT_X, TransactionType.ACCUMULATE, 10, 100, null, 1);
    trade(stock, DEPOT_Y, TransactionType.ACCUMULATE, 10, 120, null, 2);
    trade(stock, DEPOT_Z, TransactionType.ACCUMULATE, 10, 50, null, 2);
    trade(stock, DEPOT_X, TransactionType.REDUCE, 5, 100, null, 3);
    // Pool of 2 200 for 20 units, a fifth of it leaves with the five sold units: 1 650 for 15 units
    assertOpen(value(new Request(new Group(SECURITY, PORTFOLIO_A), day(5), 100, 1, 15, false)), -150, 1650);
  }

  @Test
  @DisplayName("A transaction after the valuation date does not change the position of that date")
  void transactionAfterValuationDateIsIgnored() {
    Security stock = direct("CHF");
    trade(stock, DEPOT_X, TransactionType.ACCUMULATE, 10, 100, null, 1);
    trade(stock, DEPOT_X, TransactionType.ACCUMULATE, 10, 120, null, 3);
    assertOpen(value(new Request(new Group(SECURITY, null), day(2), 100, 1, 10, false)), 0, 1000);
  }

  @Test
  @DisplayName("Units that differ from the holdings leave the open figures unknown")
  void unitsDifferFromHoldings() {
    Security stock = direct("CHF");
    trade(stock, DEPOT_X, TransactionType.ACCUMULATE, 10, 100, null, 1);
    OpenValue open = value(new Request(new Group(SECURITY, null), day(5), 100, 1, 11, false));
    assertThat(open.gainLossMC()).isNull();
    assertThat(open.percentage()).isNull();
  }

  @Test
  @DisplayName("A USD purchase without the rate of its day leaves the open figures unknown")
  void bookingRateMissing() {
    Security stock = direct("USD");
    Transaction buy = trade(stock, DEPOT_X, TransactionType.ACCUMULATE, 10, 100, null, 1);
    buy.getCashaccount().setCurrency("USD");
    OpenValue open = value(new Request(new Group(SECURITY, null), day(5), 100, 0.9, 10, false));
    assertThat(open.gainLossMC()).isNull();
    assertThat(open.baseMC()).isNull();
  }

  @Test
  @DisplayName("Short CFD, two contracts at CHF 5 per point from 1 010, valued at 980: +300 and +2.97 %")
  void shortCfd() {
    Security cfd = margin(SpecialInvestmentInstruments.CFD);
    open(cfd, DEPOT_X, TransactionType.REDUCE, 2, 1010, 5, null);
    assertOpen(value(new Request(new Group(SECURITY, null), day(5), 980, 1, -10, true)), 300, 10_100);
  }

  @Test
  @DisplayName("The opening fee of a CFD stays out of the open result and its base")
  void shortCfdWithOpeningFee() {
    Security cfd = margin(SpecialInvestmentInstruments.CFD);
    open(cfd, DEPOT_X, TransactionType.REDUCE, 2, 1010, 5, 20.0);
    assertOpen(value(new Request(new Group(SECURITY, null), day(5), 980, 1, -10, true)), 300, 10_100);
  }

  @Test
  @DisplayName("The long CFD with the same prices has the opposite sign")
  void longCfd() {
    Security cfd = margin(SpecialInvestmentInstruments.CFD);
    open(cfd, DEPOT_X, TransactionType.ACCUMULATE, 2, 1010, 5, null);
    assertOpen(value(new Request(new Group(SECURITY, null), day(5), 980, 1, 10, true)), -300, 10_100);
  }

  @Test
  @DisplayName("Forex partly offset across portfolios: entries kept apart, amount equals the holding formula")
  void forexPartlyOffsetAcrossPortfolios() {
    Security forex = margin(SpecialInvestmentInstruments.FOREX);
    open(forex, DEPOT_X, TransactionType.ACCUMULATE, 10_000, 0.92, 1, null);
    open(forex, DEPOT_Z, TransactionType.REDUCE, 6_000, 0.94, 1, null);
    double price = 0.91;
    double heldUnits = 4_000;
    OpenValue open = value(new Request(new Group(SECURITY, null), day(5), price, 1, heldUnits, true));
    // Long 10 000 from 0.92 loses 100, short 6 000 from 0.94 gains 180
    assertOpen(open, 80, 9_200 + 5_640);
    double averagePrice = (9_200 - 5_640) / heldUnits;
    assertThat(open.gainLossMC()).isEqualTo(heldUnits * (price - averagePrice), within(EXACT));

    OpenValue portfolioA = value(new Request(new Group(SECURITY, PORTFOLIO_A), day(5), price, 1, 10_000, true));
    OpenValue portfolioB = value(new Request(new Group(SECURITY, PORTFOLIO_B), day(5), price, 1, -6_000, true));
    assertOpen(portfolioA, -100, 9_200);
    assertOpen(portfolioB, 180, 5_640);
  }

  private OpenValue value(Request request) {
    return valuation.value(tenant, List.of(request, request)).get(request);
  }

  private static void assertOpen(OpenValue open, double gainLossMC, double baseMC) {
    assertThat(open.gainLossMC()).isEqualTo(gainLossMC, within(EXACT));
    assertThat(open.baseMC()).isEqualTo(baseMC, within(EXACT));
    assertThat(open.percentage()).isEqualTo(gainLossMC / baseMC * 100, within(EXACT));
  }

  private static Security direct(String currency) {
    return security(currency, AssetclassType.EQUITIES, SpecialInvestmentInstruments.DIRECT_INVESTMENT);
  }

  private static Security margin(SpecialInvestmentInstruments instrument) {
    return security("CHF",
        instrument == SpecialInvestmentInstruments.FOREX ? AssetclassType.CURRENCY_PAIR : AssetclassType.EQUITIES,
        instrument);
  }

  private static Security security(String currency, AssetclassType categoryType,
      SpecialInvestmentInstruments instrument) {
    Assetclass assetclass = new Assetclass();
    assetclass.setCategoryType(categoryType);
    assetclass.setSpecialInvestmentInstrument(instrument);
    Security security = new Security();
    security.setIdSecuritycurrency(SECURITY);
    security.setName("Test");
    security.setCurrency(currency);
    security.setAssetClass(assetclass);
    return security;
  }

  private static Cashaccount chf() {
    Cashaccount cashaccount = new Cashaccount();
    cashaccount.setCurrency("CHF");
    return cashaccount;
  }

  private static LocalDate day(int dayOfMonth) {
    return LocalDate.of(2024, 1, dayOfMonth);
  }

  private Transaction trade(Security security, int depot, TransactionType type, double units, double quotation,
      Double transactionCost, int dayOfMonth) {
    Transaction transaction = new Transaction(depot, chf(), security, units, quotation, type, null, transactionCost,
        null, LocalDateTime.of(day(dayOfMonth), LocalTime.of(10, 0)), null);
    return add(transaction);
  }

  /** Opens a margin position; a sale without a connected transaction opens a short position. */
  private void open(Security security, int depot, TransactionType type, double units, double quotation,
      double valuePerPoint, Double transactionCost) {
    Transaction transaction = new Transaction(depot, chf(), security, units, quotation, type, null, transactionCost,
        null, LocalDateTime.of(day(1), LocalTime.of(10, nextId)), null);
    transaction.setAssetInvestmentValue2(valuePerPoint);
    add(transaction).setCashaccountAmount(transactionCost == null ? 0 : -transactionCost);
  }

  private Transaction add(Transaction transaction) {
    transaction.setIdTransaction(nextId++);
    // Fills the business date as persisting would
    transaction.onPrePersist();
    transactions.add(transaction);
    return transaction;
  }
}
