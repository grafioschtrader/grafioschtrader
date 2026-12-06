package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Regenerates the custody fees of a real securities account against {@code grafioschtrader_t}. The fixture is its own
 * tenant and is rolled back after each test, so the test needs no earlier suite and leaves nothing behind.
 *
 * <p>
 * The expected fees are computed by hand from the fee model: 1 % a year of the value held at every month end, billed
 * per quarter at its end. Security A (100 units at 100) is held all year, security B (40 units at 50) from July. A
 * quarter therefore costs 3 × 10'000 × 1 % / 12 = 25.00 without B and 3 × 12'000 × 1 % / 12 = 30.00 with it. The
 * account closes on 31 December 2025, which fixes the end of the period independently of the day the test runs.
 * </p>
 */
@GTIntegrationTestContext
@Transactional
class CustodyFeeRegenerationServiceTest {

  private static final LocalDate CLOSE = LocalDate.of(2025, 12, 31);

  private static final String MODEL = """
      rules:
        - name: Trade
          condition: 'true'
          expression: '0'
      custody:
        periods:
      %s
      """;

  private static final String PERIOD = """
          - validFrom: '%s'
            %s
            status: VERIFIED
            source: 'Test contract'
            currency: CHF
            valuation: MONTHLY
            observationDay: 0
            billingMonths: 3
            collection: END
            billingDay: 0
            dayCount: ACTUAL_365
            amount: 'assetValue * 0.01'
      """;

  @PersistenceContext
  private EntityManager em;
  @Autowired
  private CustodyFeeRegenerationService service;
  @Autowired
  private TransactionJpaRepository transactionJpaRepository;
  @Autowired
  private JdbcTemplate jdbcTemplate;

  private Tenant tenant;
  private Cashaccount cash;
  private Securityaccount account;

  @Test
  @DisplayName("Books the quarterly fees, replaces them on a second run and leaves a manual fee alone")
  void regeneratesQuarterlyFees() throws Exception {
    fixture(period("2025-01-01", null));
    Transaction manual = new Transaction(cash, 7.0, TransactionType.FEE, LocalDate.of(2025, 5, 15).atTime(12, 0));
    manual.setIdTenant(tenant.getId());
    manual.setIdSecurityaccount(account.getId());
    manual.setNote("Manual account fee");
    transactionJpaRepository.saveOnlyAttributes(manual, null, Set.of());

    for (int run = 1; run <= 2; run++) {
      CustodyFeeRegenerationService.Result result = service.regenerate(account.getId());
      em.flush();
      em.clear();
      assertThat(result.deleted()).isEqualTo(run == 1 ? 0 : 4);
      assertThat(result.booked()).isEqualTo(4);
      List<Transaction> fees = transactionJpaRepository.findGeneratedCustodyFees(tenant.getId(), account.getId());
      assertThat(fees).extracting(Transaction::getTransactionDate).containsExactly(LocalDate.of(2025, 3, 31),
          LocalDate.of(2025, 6, 30), LocalDate.of(2025, 9, 30), CLOSE);
      assertThat(fees).extracting(Transaction::getCashaccountAmount).containsExactly(-25.0, -25.0, -30.0, -30.0);
    }

    assertThat(transactionJpaRepository.findById(manual.getIdTransaction())).isPresent();
    Double cashBalance = jdbcTemplate.queryForObject(
        "SELECT SUM(cashaccount_amount) FROM transaction WHERE id_cash_account = ?", Double.class, cash.getId());
    Double holdBalance = jdbcTemplate.queryForObject("SELECT balance FROM hold_cashaccount_balance "
        + "WHERE id_securitycash_account = ? ORDER BY from_hold_date DESC LIMIT 1", Double.class, cash.getId());
    assertThat(holdBalance).isCloseTo(cashBalance, within(0.005));
    assertThat(cashBalance).isCloseTo(-10000.0 - 2000.0 - 7.0 - 110.0, within(0.005));
  }

  @Test
  @DisplayName("A day without tariff refuses the run and keeps the previously generated fees")
  void missingTariffKeepsPreviousFees() throws Exception {
    fixture(period("2025-01-01", "2025-03-31") + period("2025-05-01", null));
    Transaction previous = new Transaction(cash, 12.0, TransactionType.FEE, LocalDate.of(2025, 3, 31).atTime(23, 0));
    previous.setIdTenant(tenant.getId());
    previous.setIdSecurityaccount(account.getId());
    previous.setNote(CustodyFeeRegenerationService.MARKER + " " + account.getName());
    transactionJpaRepository.saveOnlyAttributes(previous, null, Set.of());
    em.flush();

    assertThatThrownBy(() -> service.regenerate(account.getId())).isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("No custody tariff for 2025-04-01");
    assertThat(transactionJpaRepository.findGeneratedCustodyFees(tenant.getId(), account.getId()))
        .extracting(Transaction::getIdTransaction).containsExactly(previous.getIdTransaction());
  }

  private static String period(String validFrom, String validTo) {
    return PERIOD.formatted(validFrom, validTo == null ? "" : "validTo: '" + validTo + "'");
  }

  /** Tenant, portfolio, cash account, securities account with the fee model, two securities, their quotes and buys. */
  private void fixture(String periods) throws Exception {
    tenant = new Tenant("Custody regeneration test", "CHF", 0, TenantKindType.MAIN, false);
    em.persist(tenant);
    Portfolio portfolio = new Portfolio(tenant.getId(), "Custody regeneration", "CHF");
    em.persist(portfolio);
    cash = new Cashaccount("Custody cash", null, "CHF", portfolio);
    cash.setIdTenant(tenant.getId());
    // Overdraft is allowed, so the buys need no deposit in front of them
    cash.setBorrowingRate(0.0);
    em.persist(cash);
    account = new Securityaccount("Custody depot", portfolio);
    account.setIdTenant(tenant.getId());
    account.setActiveToDate(CLOSE);
    account.setTradingPlatformPlan(em.createQuery("SELECT p FROM TradingPlatformPlan p", TradingPlatformPlan.class)
        .setMaxResults(1).getSingleResult());
    account.setFeeModelYaml(MODEL.formatted(periods.stripTrailing()));
    em.persist(account);
    Security a = security("Custody test A", "CH0000000CA1", LocalDate.of(2025, 1, 2), 100.0);
    Security b = security("Custody test B", "CH0000000CB2", LocalDate.of(2025, 7, 1), 50.0);
    em.flush();
    buy(a, 100, 100.0, LocalDate.of(2025, 1, 10));
    buy(b, 40, 50.0, LocalDate.of(2025, 7, 15));
    em.flush();
  }

  private Security security(String name, String isin, LocalDate quoteDate, double close) {
    Assetclass assetclass = em.createQuery("SELECT a FROM Assetclass a", Assetclass.class).getResultList().stream()
        .filter(c -> c.getCategoryType() == AssetclassType.EQUITIES
            && c.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.DIRECT_INVESTMENT)
        .findFirst().orElseThrow();
    Stockexchange exchange = em
        .createQuery("SELECT s FROM Stockexchange s WHERE s.mic IS NOT NULL", Stockexchange.class).setMaxResults(1)
        .getSingleResult();
    Security security = new Security(name, "CHF", assetclass, exchange, LocalDate.of(2000, 1, 1),
        LocalDate.of(2099, 12, 31), null, null, isin);
    em.persist(security);
    em.persist(new Historyquote(security.getId(), HistoryquoteCreateType.MANUAL_IMPORTED, quoteDate, close));
    return security;
  }

  private void buy(Security security, double units, double price, LocalDate date) throws Exception {
    Transaction t = new Transaction(account.getId(), cash, security, units, price, TransactionType.ACCUMULATE, null,
        null, null, date.atTime(10, 0), null);
    t.setIdTenant(tenant.getId());
    t.setCashaccountAmount(-units * price);
    transactionJpaRepository.saveOnlyAttributes(t, null, Set.of());
  }
}
