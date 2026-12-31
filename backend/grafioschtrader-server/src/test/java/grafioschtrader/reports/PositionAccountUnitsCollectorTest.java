package grafioschtrader.reports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import grafioschtrader.config.NegativeIdNumberCreater;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Transaction;
import grafioschtrader.instrument.CostBasisMethods;
import grafioschtrader.instrument.SecurityCalcService;
import grafioschtrader.reportviews.DateTransactionCurrencypairMap;
import grafioschtrader.reportviews.securityaccount.PositionAccountUnits;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TransactionType;

/**
 * The units of a position over several security accounts, split by account, on the real position calculation.
 */
class PositionAccountUnitsCollectorTest {

  private static final LocalDate UNTIL_DATE = LocalDate.of(2025, 1, 1);

  private int nextId = 1;

  // Split 1:2 on 2024-06-01. Depot A: 100 bought before it, 50 sold after it = 150. Depot B: 30 bought before it = 60.
  // Depot C: 10 bought and sold after it = 0
  @Test
  @DisplayName("Each account gets its own split adjusted units, a sold out account stays with zero")
  void unitsPerAccount() {
    Security stock = stock();
    Portfolio first = portfolio(1, "Alpha");
    Portfolio second = portfolio(2, "beta");
    var accounts = List.of(account(11, "Depot A", second), account(12, "Depot B", first),
        account(13, "Depot C", first));
    var collector = new PositionAccountUnitsCollector(accounts);
    Map<Security, SecurityPositionSummary> positions = new HashMap<>();
    var service = new SecurityCalcService();
    ReflectionTestUtils.setField(service, "negativeIdNumberCreater", new NegativeIdNumberCreater());
    var globalparameters = mock(GlobalparametersService.class);
    when(globalparameters.getCurrencyPrecision()).thenReturn(Map.of("CHF", 2));
    ReflectionTestUtils.setField(service, "globalparametersService", globalparameters);
    var currencies = new DateTransactionCurrencypairMap("CHF", UNTIL_DATE, List.of(), List.of(), true, true,
        LocalDate.now());
    Map<Integer, List<Securitysplit>> splits = Map.of(1,
        List.of(new Securitysplit(1, LocalDate.of(2024, 6, 1), 1, 2, CreateType.ADD_MODIFIED_USER)));

    for (Transaction transaction : List.of(trade(11, stock, TransactionType.ACCUMULATE, 100, 1),
        trade(11, stock, TransactionType.REDUCE, 50, 7), trade(12, stock, TransactionType.ACCUMULATE, 30, 2),
        trade(13, stock, TransactionType.ACCUMULATE, 10, 7), trade(13, stock, TransactionType.REDUCE, 10, 8))) {
      service.calcSingleSecurityTransaction(transaction, positions, splits, false, currencies,
          CostBasisMethods.AVERAGE_ONLY);
      collector.accept(transaction, positions.get(stock));
    }
    collector.assignTo(positions.values());

    SecurityPositionSummary position = positions.get(stock);
    assertThat(position.units).isEqualTo(210.0);
    assertThat(position.accountUnits).containsExactly(new PositionAccountUnits(1, "Alpha", 12, "Depot B", 60.0),
        new PositionAccountUnits(1, "Alpha", 13, "Depot C", 0.0),
        new PositionAccountUnits(2, "beta", 11, "Depot A", 150.0));
  }

  private Transaction trade(int idSecurityaccount, Security security, TransactionType type, double units, int month) {
    Cashaccount cashaccount = new Cashaccount();
    cashaccount.setCurrency("CHF");
    Transaction transaction = new Transaction(idSecurityaccount, cashaccount, security, units, 10.0, type, null, null,
        null, LocalDateTime.of(2024, month, 10, 10, 0), null);
    transaction.setIdTransaction(nextId++);
    return transaction;
  }

  private static Security stock() {
    Assetclass assetclass = new Assetclass();
    assetclass.setCategoryType(AssetclassType.EQUITIES);
    assetclass.setSpecialInvestmentInstrument(SpecialInvestmentInstruments.DIRECT_INVESTMENT);
    Security security = new Security();
    security.setIdSecuritycurrency(1);
    security.setName("Stock");
    security.setCurrency("CHF");
    security.setAssetClass(assetclass);
    return security;
  }

  private static Portfolio portfolio(int id, String name) {
    Portfolio portfolio = new Portfolio();
    ReflectionTestUtils.setField(portfolio, "idPortfolio", id);
    portfolio.setName(name);
    return portfolio;
  }

  private static Securityaccount account(int id, String name, Portfolio portfolio) {
    Securityaccount account = new Securityaccount();
    account.setIdSecuritycashAccount(id);
    account.setName(name);
    account.setPortfolio(portfolio);
    return account;
  }
}
