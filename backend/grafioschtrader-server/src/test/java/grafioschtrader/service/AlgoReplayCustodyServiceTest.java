package grafioschtrader.service;

import static org.assertj.core.api.Assertions.*;

import java.time.LocalDate;
import java.util.*;

import org.junit.jupiter.api.Test;

import grafioschtrader.dto.CustodyOpeningState;
import grafioschtrader.entities.*;

/** Checks captured custody terms, settlement-account ownership and charges from shipped fee models. */
class AlgoReplayCustodyServiceTest {
  private static final LocalDate OPEN = LocalDate.of(2025, 12, 31);
  private static final LocalDate END = LocalDate.of(2026, 3, 31);
  /** The custody fragments shipped under resources/fee-models/custody and appended by the V0_37_1 migration. */
  private static final List<String> BROKERS = List.of("saxo", "postfinance", "migros", "migros-pension", "swissquote",
      "cornertrader");
  private static final String MODEL = """
      rules:
        - name: Trade
          condition: 'true'
          expression: '10'
      custody:
        periods:
          - validFrom: '2025-01-01'
            status: ASSUMED
            source: 'Test contract'
            note: 'Test settlement convention'
            currency: CHF
            valuation: NONE
            billingMonths: 3
            collection: START
            billingDay: 0
            dayCount: ACTUAL_ACTUAL
            amount: '18'
            creditAmount: 18
            creditEligibility: 'true'
      """;

  private Securityaccount account() {
    Portfolio portfolio = new Portfolio();
    portfolio.setIdPortfolio(20);
    Securityaccount account = new Securityaccount();
    account.setIdSecuritycashAccount(30);
    account.setName("Depot");
    account.setPortfolio(portfolio);
    TradingPlatformPlan plan = new TradingPlatformPlan();
    plan.setFeeModelYaml(MODEL);
    account.setTradingPlatformPlan(plan);
    return account;
  }

  private Cashaccount cash(Securityaccount account, String currency) {
    Cashaccount cash = new Cashaccount();
    cash.setIdSecuritycashAccount(40);
    cash.setPortfolio(account.getPortfolio());
    cash.setCurrency(currency);
    return cash;
  }

  private AlgoReplayInputs.Snapshot inputs() {
    return new AlgoReplayInputs.Snapshot(3, false, false, 0, Map.of(), Map.of(), Map.of(), List.of());
  }

  @Test
  void freezesWholeAccountOverrideInsteadOfMergingPlan() {
    var account = account();
    account.setFeeModelYaml(MODEL.replace("amount: '18'", "amount: '5'"));
    var snapshot = AlgoReplayCustodyService.capture(inputs(), List.of(account), List.of(cash(account, "CHF")), null,
        OPEN, END);
    account.setFeeModelYaml(MODEL);
    assertThat(snapshot.feeModels().get(30)).contains("amount: '5'");
    assertThat(snapshot.custodyOpening().get(30).cashaccount()).isEqualTo(40);
    var restored = AlgoReplayInputs.read(AlgoReplayInputs.write(snapshot));
    assertThat(restored.feeModels()).isEqualTo(snapshot.feeModels());
    assertThat(restored.custodyOpening()).isEqualTo(snapshot.custodyOpening());
  }

  @Test
  void explicitFreeCustodyNeedsNoFeeCurrencyCashAccount() {
    var account = account();
    account
        .setFeeModelYaml(MODEL.replace("amount: '18'", "amount: '0'").replace("creditAmount: 18", "creditAmount: 0"));
    var snapshot = AlgoReplayCustodyService.capture(inputs(), List.of(account), List.of(), null, OPEN, END);
    assertThat(snapshot.custodyOpening().get(30).cashaccount()).isNull();
  }

  @Test
  void midCycleOpeningStartsWithoutAnyOpeningState() {
    var account = account();
    var cash = List.of(cash(account, "CHF"));
    LocalDate midCycle = LocalDate.of(2026, 2, 15);
    LocalDate end = LocalDate.of(2026, 5, 31);
    var none = AlgoReplayCustodyService.capture(inputs(), List.of(account), cash, null, midCycle, end).custodyOpening()
        .get(30);
    assertThat(none).isEqualTo(new CustodyOpeningState(40, 0.0, 0.0, 0.0, AlgoReplayCustodyService.ZERO_ASSUMED));
    var partial = AlgoReplayCustodyService
        .capture(inputs(), List.of(account), cash, "Depot: {accruedFees: 4.5}", midCycle, end).custodyOpening().get(30);
    assertThat(partial).isEqualTo(new CustodyOpeningState(40, 4.5, 0.0, 0.0, AlgoReplayCustodyService.ZERO_ASSUMED));
  }

  /**
   * A manual-cash environment funded only in USD would stop at the first CHF custody charge; the CHF account of the
   * portfolio is proposed, and the replay then accepts the environment.
   */
  @Test
  void manualCashAddsForgottenSettlementAccount() {
    var account = account();
    var chf = cash(account, "CHF");
    var usd = cash(account, "USD");
    usd.setIdSecuritycashAccount(41);
    var all = List.of(chf, usd);
    assertThat(AlgoReplayCustodyService.missingSettlementAccount(account, all, Set.of(41), OPEN, END)).contains(40);
    assertThatCode(() -> AlgoReplayCustodyService.capture(inputs(), List.of(account), all, null, OPEN, END))
        .doesNotThrowAnyException();
    assertThat(AlgoReplayCustodyService.missingSettlementAccount(account, all, Set.of(40, 41), OPEN, END)).isEmpty();
    account
        .setFeeModelYaml(MODEL.replace("amount: '18'", "amount: '0'").replace("creditAmount: 18", "creditAmount: 0"));
    assertThat(AlgoReplayCustodyService.missingSettlementAccount(account, all, Set.of(41), OPEN, END)).isEmpty();
  }

  /** The creation preview applies the check of a replay start, so it reports what the first run would refuse. */
  @Test
  void creationPreviewReportsWhatTheFirstRunWouldRefuse() {
    var account = account();
    var usd = cash(account, "USD");
    assertThat(AlgoReplayCustodyService.settlementProblem(List.of(account), List.of(usd), OPEN, END))
        .hasValueSatisfying(
            problem -> assertThat(problem).contains("REPLAY_CUSTODY_FAILED").contains("Depot").contains("select one"));
    assertThat(AlgoReplayCustodyService.settlementProblem(List.of(account), List.of(cash(account, "CHF")), OPEN, END))
        .isEmpty();
  }

  @Test
  void ambiguousAndForeignPortfolioSettlementAreRejectedBeforeRun() {
    var account = account();
    var first = cash(account, "CHF");
    var second = cash(account, "CHF");
    second.setIdSecuritycashAccount(41);
    assertThatThrownBy(
        () -> AlgoReplayCustodyService.capture(inputs(), List.of(account), List.of(first, second), null, OPEN, END))
            .hasMessageContaining("select one");
    Portfolio other = new Portfolio();
    other.setIdPortfolio(99);
    second.setPortfolio(other);
    String yaml = "Depot: {cashaccount: 41, accruedFees: 0, remainingCredits: 0, billedThisYear: 0, assumption: statement}";
    assertThatThrownBy(
        () -> AlgoReplayCustodyService.capture(inputs(), List.of(account), List.of(first, second), yaml, OPEN, END))
            .hasMessageContaining("select one");
  }

  /**
   * Every shipped schedule must carry a replay across its whole history: no unresolved gap, and each tariff change on a
   * billing cycle boundary.
   */
  @Test
  void shippedBrokerFragmentsCoverLongHistoricalReplay() throws Exception {
    for (String broker : BROKERS) {
      var config = CustodyFeeEngine.parse(brokerModel(broker));
      assertThatCode(() -> new CustodyFeeEngine(config, LocalDate.of(2020, 1, 8), LocalDate.of(2026, 9, 20), null))
          .as(broker).doesNotThrowAnyException();
    }
  }

  private String brokerModel(String broker) throws Exception {
    try (var input = getClass().getResourceAsStream("/fee-models/custody/" + broker + ".yaml")) {
      return MODEL.substring(0, MODEL.indexOf("custody:"))
          + new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }
  }
}
