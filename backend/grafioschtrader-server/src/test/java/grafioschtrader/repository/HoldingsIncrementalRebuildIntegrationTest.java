package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * The hold rows a booking maintains incrementally must equal those of a full rebuild of the tenant, including the
 * currency pairs they reference.
 *
 * <p>
 * Every booking rebuilds the cash balance of one account ({@code HoldCashaccountBalanceJpaRepositoryImpl.replayFrom})
 * and, for a security transaction, the holdings of one security in one account
 * ({@code rebuildHoldingsForSecurityaccountAndSecurity}). Both resolve only the currency pairs and splits that one
 * account or security needs, while the full rebuilds read every pair and split of the tenant. The fixture is built so
 * that both pairs of each row are required: tenant in CHF, portfolio in GBP, a USD cash account and a USD security with
 * a split between the purchase and the sale.
 * </p>
 *
 * <p>
 * The transactions are persisted directly and the two incremental paths are then called as the write path of
 * {@code TransactionJpaRepositoryImpl} calls them, which keeps the test independent of the validations of a booking.
 * The fixture is its own and is rolled back after the test; it never starts the numbered resource suites.
 * </p>
 */
@GTIntegrationTestContext
@Transactional
class HoldingsIncrementalRebuildIntegrationTest {

  private static final String CASH_SQL = """
      SELECT id_securitycash_account, from_hold_date, to_hold_date, withdrawl_deposit, accumulate_reduce, balance,
             id_currency_pair_tenant, id_currency_pair_portfolio
        FROM hold_cashaccount_balance WHERE id_tenant = ?1 ORDER BY id_securitycash_account, from_hold_date""";

  private static final String SECURITY_SQL = """
      SELECT id_securitycash_account, id_securitycurrency, from_hold_date, to_hold_date, holdings, split_price_factor,
             id_currency_pair_tenant, id_currency_pair_portfolio
        FROM hold_securityaccount_security WHERE id_tenant = ?1
       ORDER BY id_securitycash_account, id_securitycurrency, from_hold_date""";

  private static final LocalDate DEPOSIT_DATE = LocalDate.of(2020, 1, 6);
  private static final LocalDate BUY_DATE = LocalDate.of(2020, 2, 3);
  private static final LocalDate SPLIT_DATE = LocalDate.of(2020, 3, 2);
  private static final LocalDate SELL_DATE = LocalDate.of(2020, 4, 1);

  @PersistenceContext
  private EntityManager em;
  @Autowired
  private HoldCashaccountBalanceJpaRepository balances;
  @Autowired
  private HoldSecurityaccountSecurityJpaRepository securityHoldings;
  @Autowired
  private CurrencypairJpaRepository currencypairs;

  @Test
  @DisplayName("Hold rows maintained per booking equal a full rebuild, currency pairs and split included")
  void incrementalHoldRowsEqualFullRebuild() {
    Currencypair usdChf = requiredPair("USD", "CHF");
    Currencypair usdGbp = requiredPair("USD", "GBP");
    Security security = usdSecurity();

    Tenant tenant = new Tenant("Hold rebuild", "CHF", 0, TenantKindType.MAIN, false);
    em.persist(tenant);
    Integer idTenant = tenant.getId();
    Portfolio portfolio = new Portfolio(idTenant, "Hold rebuild GBP", "GBP");
    em.persist(portfolio);
    Cashaccount usdCash = new Cashaccount("Hold rebuild USD", 0.0, "USD", portfolio);
    usdCash.setIdTenant(idTenant);
    em.persist(usdCash);
    Securityaccount account = new Securityaccount("Hold rebuild depot", portfolio);
    account.setIdTenant(idTenant);
    account.setTradingPlatformPlan(em.createQuery("SELECT p FROM TradingPlatformPlan p", TradingPlatformPlan.class)
        .setMaxResults(1).getSingleResult());
    em.persist(account);

    Transaction deposit = new Transaction(usdCash, 10000.0, TransactionType.DEPOSIT, DEPOSIT_DATE.atTime(12, 0));
    bookCash(deposit, idTenant);
    Transaction buy = new Transaction(account.getId(), usdCash, security, -1000.0, 10.0, 100.0,
        TransactionType.ACCUMULATE, 0.0, 0.0, null, BUY_DATE.atTime(12, 0), null, null, null, false);
    bookSecurity(buy, idTenant, account, security);
    Securitysplit split = new Securitysplit(security.getIdSecuritycurrency(), SPLIT_DATE, 1, 2,
        CreateType.ADD_MODIFIED_USER);
    split.setCreateModifyTime(LocalDateTime.now());
    em.persist(split);
    Transaction sell = new Transaction(account.getId(), usdCash, security, 600.0, 5.0, 120.0, TransactionType.REDUCE,
        0.0, 0.0, null, SELL_DATE.atTime(12, 0), null, null, null, false);
    bookSecurity(sell, idTenant, account, security);

    List<List<Object>> cashIncremental = readRows(CASH_SQL, idTenant);
    List<List<Object>> securityIncremental = readRows(SECURITY_SQL, idTenant);
    assertThat(cashIncremental).as("cash hold rows of the fixture").hasSize(3);
    assertThat(securityIncremental).as("security hold rows of the fixture").isNotEmpty();
    // Columns 6 and 7 are the currency pairs to the tenant and the portfolio currency: both are required on every row,
    // which is what makes the on-demand lookup of the incremental paths observable.
    assertThat(cashIncremental).allSatisfy(row -> assertPairs(row, usdChf, usdGbp));
    assertThat(securityIncremental).allSatisfy(row -> assertPairs(row, usdChf, usdGbp));

    balances.createCashaccountBalanceEntireByTenant(idTenant);
    securityHoldings.createSecurityHoldingsEntireByTenant(idTenant);

    assertThat(readRows(CASH_SQL, idTenant)).as("hold_cashaccount_balance per booking vs. full rebuild")
        .isEqualTo(cashIncremental);
    assertThat(readRows(SECURITY_SQL, idTenant)).as("hold_securityaccount_security per booking vs. full rebuild")
        .isEqualTo(securityIncremental);
  }

  @Test
  @DisplayName("A purchase at midnight of the split date is not split again, whichever way the rows are rebuilt")
  void splitSortsBeforeATradeOfTheSameTime() {
    Security security = usdSecurity();
    em.createQuery("DELETE FROM Securitysplit s WHERE s.idSecuritycurrency = ?1").setParameter(1, security.getId())
        .executeUpdate();
    Tenant tenant = new Tenant("Hold split order", "USD", 0, TenantKindType.MAIN, false);
    em.persist(tenant);
    Integer idTenant = tenant.getId();
    Portfolio portfolio = new Portfolio(idTenant, "Hold split order", "USD");
    em.persist(portfolio);
    Cashaccount cash = new Cashaccount("Hold split order USD", 0.0, "USD", portfolio);
    cash.setIdTenant(idTenant);
    em.persist(cash);
    Securityaccount early = custody("Early", portfolio);
    Securityaccount onSplitDate = custody("On split date", portfolio);
    bookCash(new Transaction(cash, 10000.0, TransactionType.DEPOSIT, DEPOSIT_DATE.atTime(12, 0)), idTenant);
    Securitysplit split = new Securitysplit(security.getIdSecuritycurrency(), SPLIT_DATE, 1, 2,
        CreateType.ADD_MODIFIED_USER);
    split.setCreateModifyTime(LocalDateTime.now());
    em.persist(split);
    bookSecurity(purchase(early, cash, security, 10, BUY_DATE), idTenant, early, security);
    for (Securityaccount account : List.of(early, onSplitDate)) {
      bookSecurity(purchase(account, cash, security, 5, SPLIT_DATE), idTenant, account, security);
    }

    assertOpenHoldings(idTenant, early, 25, onSplitDate, 5);
    securityHoldings.createSecurityHoldingsEntireByTenant(idTenant);
    assertOpenHoldings(idTenant, early, 25, onSplitDate, 5);
    securityHoldings.rebuildHoldingsForSecurity(security.getIdSecuritycurrency());
    assertOpenHoldings(idTenant, early, 25, onSplitDate, 5);
  }

  private Securityaccount custody(String name, Portfolio portfolio) {
    Securityaccount account = new Securityaccount(name, portfolio);
    account.setIdTenant(portfolio.getIdTenant());
    account.setTradingPlatformPlan(em.createQuery("SELECT p FROM TradingPlatformPlan p", TradingPlatformPlan.class)
        .setMaxResults(1).getSingleResult());
    em.persist(account);
    return account;
  }

  private static Transaction purchase(Securityaccount account, Cashaccount cash, Security security, double units,
      LocalDate date) {
    return new Transaction(account.getId(), cash, security, -units * 100, units, 100.0, TransactionType.ACCUMULATE, 0.0,
        0.0, null, date.atStartOfDay(), null, null, null, false);
  }

  private void assertOpenHoldings(Integer idTenant, Securityaccount first, double firstUnits, Securityaccount second,
      double secondUnits) {
    List<List<Object>> open = readRows(SECURITY_SQL, idTenant).stream().filter(row -> row.get(3) == null).toList();
    assertThat(open).hasSize(2).allSatisfy(row -> {
      double units = ((Number) row.get(4)).doubleValue();
      assertThat(units).isEqualTo(((Number) row.get(0)).intValue() == first.getId() ? firstUnits : secondUnits);
      assertThat(((Number) row.get(5)).doubleValue()).as("price factor after the split").isEqualTo(1.0);
    });
    assertThat(open).extracting(row -> ((Number) row.get(0)).intValue()).containsExactlyInAnyOrder(first.getId(),
        second.getId());
  }

  private void bookCash(Transaction transaction, Integer idTenant) {
    transaction.setIdTenant(idTenant);
    em.persist(transaction);
    em.flush();
    balances.adjustCashaccountBalance(transaction, null);
    em.flush();
  }

  private void bookSecurity(Transaction transaction, Integer idTenant, Securityaccount account, Security security) {
    bookCash(transaction, idTenant);
    securityHoldings.rebuildHoldingsForSecurityaccountAndSecurity(account, security.getIdSecuritycurrency());
    em.flush();
  }

  private static void assertPairs(List<Object> row, Currencypair tenantPair, Currencypair portfolioPair) {
    assertThat(((Number) row.get(6)).intValue()).as("currency pair to the tenant currency")
        .isEqualTo(tenantPair.getIdSecuritycurrency());
    assertThat(((Number) row.get(7)).intValue()).as("currency pair to the portfolio currency")
        .isEqualTo(portfolioPair.getIdSecuritycurrency());
  }

  /** The pair must exist beforehand; otherwise the write path would create it and the test would call a connector. */
  private Currencypair requiredPair(String from, String to) {
    Currencypair pair = currencypairs.findByFromCurrencyAndToCurrency(from, to);
    assertThat(pair).as("currency pair %s/%s in the test database", from, to).isNotNull();
    return pair;
  }

  /** Any ordinary USD security of the test database; a margin instrument would take the margin branch instead. */
  private Security usdSecurity() {
    return em
        .createQuery("SELECT s FROM Security s WHERE s.currency = 'USD' ORDER BY s.idSecuritycurrency", Security.class)
        .getResultList().stream().filter(s -> !s.isMarginInstrument() && s.getIdLinkSecuritycurrency() == null)
        .findFirst().orElseThrow(() -> new AssertionError("No ordinary USD security in the test database"));
  }

  @SuppressWarnings("unchecked")
  private List<List<Object>> readRows(String sql, Integer idTenant) {
    em.flush();
    em.clear();
    return ((List<Object[]>) em.createNativeQuery(sql).setParameter(1, idTenant).getResultList()).stream()
        .map(Arrays::asList).toList();
  }
}
