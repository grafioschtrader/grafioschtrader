package grafioschtrader.reportviews.securitydividends;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Transaction;
import grafioschtrader.reportviews.DateTransactionCurrencypairMap;
import grafioschtrader.reportviews.securitydividends.SecurityDividendsYearGroup.MarginTracker;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TransactionType;

/**
 * Tests the projected finance cost of open margin positions in the dividends report. The daily finance cost of the
 * opening transaction applies to the whole position, like the proposal of the finance cost dialog.
 */
class HypotheticalFinanceCostTest {

  private static final int YEAR = 2019;
  private static final double DAILY_COST = 3.48;

  private final Cashaccount cashaccount = new Cashaccount(1, "CHF");
  private MarginTracker tracker;

  @BeforeEach
  void openFiveContractsOnOctober11() {
    Assetclass assetclass = new Assetclass();
    assetclass.setSpecialInvestmentInstrument(SpecialInvestmentInstruments.CFD);
    Security security = new Security();
    security.setIdSecuritycurrency(10);
    security.setCurrency("CHF");
    security.setAssetClass(assetclass);
    Transaction opening = new Transaction(20, cashaccount, security, 0.0, 5.0, 10000.0, TransactionType.REDUCE, null,
        null, DAILY_COST, LocalDateTime.of(YEAR, 10, 11, 14, 36), null, null, null, Boolean.FALSE);
    opening.setAssetInvestmentValue2(1.0);
    tracker = new MarginTracker(opening, -5.0);
  }

  private double projectedCost() {
    SecurityDividendsYearGroup yearGroup = new SecurityDividendsYearGroup(YEAR, 2, Map.of("CHF", 2));
    CashAccountPosition cashAccountPosition = yearGroup.getOrCreateAccountDividendPosition(cashaccount);
    yearGroup.getOrCreateSecurityDividendsPosition(tracker.transaction.getSecurity(), null).marginOpenPositions = Map
        .of(1, tracker.copy());
    yearGroup.attachHistoryquoteAndCalcPositionTotal(Map.of(YEAR, Map.of()),
        new DateTransactionCurrencypairMap("CHF", LocalDate.of(YEAR, 12, 31), List.of(), List.of(), false), Map.of());
    return cashAccountPosition.getHypotheticalFinanceCostMC();
  }

  @Test
  @DisplayName("The daily cost covers the whole position until the end of the year")
  void wholePosition() {
    // 81 days from October 11 to December 31
    assertThat(projectedCost()).isEqualTo(-281.88);
  }

  @Test
  @DisplayName("A recorded finance cost is not projected again")
  void onlyDaysAfterTheLastFinanceCost() {
    tracker.lastFinanceCostDate = LocalDate.of(YEAR, 12, 21);
    assertThat(projectedCost()).isEqualTo(-34.80);
  }

  @Test
  @DisplayName("After a partial close only the remaining share is projected")
  void partialClose() {
    tracker.openUnits += 3;
    assertThat(projectedCost()).isEqualTo(-112.75);
  }

  @Test
  @DisplayName("A split changes the units but not the cost of the position")
  void split() {
    tracker.applySplitFactor(10);
    assertThat(projectedCost()).isEqualTo(-281.88);
  }
}
