package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Transaction;
import grafioschtrader.service.IsinChangePairDetector.PerformedPair;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.TransactionType;

/**
 * Units of an ISIN change with a reverse split of 5 to 1, which can be recorded as ratio of the action, as split of the
 * old security, as both or as neither. The holder has 100 old units and receives 20 whenever the event is recorded.
 */
class SecurityActionTermsTest {

  private static final LocalDate ACTION_DATE = LocalDate.of(2024, 11, 7);

  @ParameterizedTest(name = "ratio {0}, split {1} days from the action date: sell {2}, buy {3}")
  @CsvSource({ "true, , 100, 20", "true, 0, 20, 20", "true, -2, 20, 20", "true, 2, 100, 20", "false, 0, 20, 20",
      "false, 2, 100, 20", "false, , 100, 100" })
  void convertsTheEventOnce(boolean ratio, Integer splitDays, double sold, double bought) {
    SecurityAction action = ratio ? action(5, 1) : action(null, null);
    List<Securitysplit> splits = splitDays == null ? List.of() : List.of(split(splitDays, 5, 1));
    List<Transaction> trades = List.of(trade(TransactionType.ACCUMULATE, 100, ACTION_DATE.minusYears(1)));

    Map<Integer, Double> units = SecurityActionService.remainingUnitsByAccount(trades, splits, ACTION_DATE, Set.of());

    assertThat(units).containsExactly(Map.entry(1, sold));
    assertThat(SecurityActionTerms.of(action, splits).convertUnits(sold)).isEqualTo(bought);
  }

  @Test
  @DisplayName("A split with another ratio or outside the window is independent of the event and converts in addition")
  void independentSplits() {
    // 100 bought, 1 to 2 three days before the action: 200 held, which the event of 5 to 1 turns into 40
    List<Securitysplit> splits = List.of(split(-3, 1, 2), split(-6, 5, 1));
    SecurityActionTerms terms = SecurityActionTerms.of(action(5, 1), splits.subList(0, 1));

    assertThat(terms.eventSplitDate()).isNull();
    assertThat(terms.convertUnits(200)).isEqualTo(40);
    assertThat(SecurityActionTerms.of(action(5, 1), splits.subList(1, 2)).eventSplitDate()).isNull();
  }

  @Test
  @DisplayName("Ratios are compared reduced: 10 to 2 is the event of 5 to 1")
  void comparesReducedRatios() {
    assertThat(SecurityActionTerms.of(action(5, 1), List.of(split(0, 10, 2))).containedInUnits()).isTrue();
  }

  @ParameterizedTest(name = "split {2} : {3} for a ratio of {0} : {1}: {4}")
  @CsvSource({ "15, 4, 500, 133, true", "15, 4, 4, 1, false", "1, 1, 100, 101, false", "3, 1, 1, 3, false" })
  void toleratesTheRoundingOfAProvider(int from, int to, int splitFrom, int splitTo, boolean event) {
    assertThat(SecurityActionTerms.of(action(from, to), List.of(split(0, splitFrom, splitTo))).containedInUnits())
        .isEqualTo(event);
  }

  @Test
  @DisplayName("A purchase on the action date is in the new basis when the event split is stored for that date")
  void purchaseOnTheActionDate() {
    List<Transaction> trades = List.of(trade(TransactionType.ACCUMULATE, 100, ACTION_DATE.minusDays(30)),
        trade(TransactionType.ACCUMULATE, 10, ACTION_DATE));

    assertThat(SecurityActionService.remainingUnitsByAccount(trades, List.of(split(0, 5, 1)), ACTION_DATE, Set.of()))
        .containsExactly(Map.entry(1, 30.0));
    assertThat(SecurityActionService.remainingUnitsByAccount(trades, List.of(), ACTION_DATE, Set.of()))
        .containsExactly(Map.entry(1, 110.0));
  }

  @Test
  @DisplayName("The user's own pair is recognized although a split lies between purchase and sale")
  void detectsAPairAcrossTheEventSplit() {
    Transaction sale = trade(TransactionType.REDUCE, 20, ACTION_DATE.plusDays(1));
    Transaction purchase = trade(TransactionType.ACCUMULATE, 20, ACTION_DATE.plusDays(1));

    assertThat(IsinChangePairDetector.detect(action(5, 1), List.of(split(0, 5, 1)),
        List.of(trade(TransactionType.ACCUMULATE, 100, ACTION_DATE.minusYears(1)), sale), List.of(purchase)))
            .containsExactly(new PerformedPair(sale, purchase, false));
  }

  @Test
  @DisplayName("Fraction price: one old unit is worth a fifth of a new one, or a whole one after the event split")
  void exchangeValueOfTheFractionPrice() {
    SecurityAction action = action(5, 1);
    action.setFractionPrice(50.0);
    Optional<IsinChangePairPrice> converted = IsinChangePairPrice.resolve(action,
        SecurityActionTerms.of(action, List.of()), null, false, 1, true);
    Optional<IsinChangePairPrice> contained = IsinChangePairPrice.resolve(action,
        SecurityActionTerms.of(action, List.of(split(0, 5, 1))), null, false, 1, true);

    assertThat(converted.orElseThrow().price()).isEqualTo(10);
    assertThat(contained.orElseThrow().price()).isEqualTo(50);
  }

  @Test
  @DisplayName("Chain: the earlier steps are found from the last one, a later or foreign action is not part of it")
  void followsTheChainBackwards() {
    SecurityAction first = step(1, 1, 2, ACTION_DATE);
    SecurityAction second = step(2, 2, 3, ACTION_DATE.plusYears(2));
    SecurityAction foreign = step(3, 7, 8, ACTION_DATE);
    SecurityAction tooLate = step(4, 9, 3, ACTION_DATE.plusYears(5));
    SecurityAction back = step(5, 3, 1, ACTION_DATE.minusYears(1));

    assertThat(
        SecurityActionChain.earlierActions(List.of(first, foreign, tooLate, second, back), 3, ACTION_DATE.plusYears(3)))
            .containsExactly(second, first, back);
  }

  @Test
  @DisplayName("Chain: the oldest open step that concerns the tenant has to be applied first")
  void firstStepToApply() {
    SecurityAction isinChange = step(1, 1, 2, ACTION_DATE);
    SecurityAction merger = step(2, 2, 3, ACTION_DATE.plusYears(2));
    List<SecurityAction> earlier = List.of(merger, isinChange);

    assertThat(SecurityActionChain.firstToApply(earlier, _ -> false, _ -> true)).contains(isinChange);
    assertThat(SecurityActionChain.firstToApply(earlier, isinChange::equals, _ -> true)).contains(merger);
    assertThat(SecurityActionChain.firstToApply(earlier, _ -> false, merger::equals)).contains(merger);
    assertThat(SecurityActionChain.firstToApply(earlier, _ -> true, _ -> true)).isEmpty();
  }

  private static SecurityAction step(int id, int idOld, int idNew, LocalDate date) {
    SecurityAction action = new SecurityAction();
    action.setIdSecurityAction(id);
    action.setSecurityOld(security(idOld));
    action.setSecurityNew(security(idNew));
    action.setActionDate(date);
    return action;
  }

  private static Security security(int id) {
    Security security = new Security();
    security.setIdSecuritycurrency(id);
    return security;
  }

  private static SecurityAction action(Integer fromFactor, Integer toFactor) {
    SecurityAction action = new SecurityAction();
    action.setActionDate(ACTION_DATE);
    action.setFromFactor(fromFactor);
    action.setToFactor(toFactor);
    return action;
  }

  private static Securitysplit split(int days, int fromFactor, int toFactor) {
    return new Securitysplit(1, ACTION_DATE.plusDays(days), fromFactor, toFactor, CreateType.CONNECTOR_CREATED);
  }

  private static Transaction trade(TransactionType type, double units, LocalDate date) {
    Transaction transaction = new Transaction();
    transaction.setIdSecurityaccount(1);
    transaction.setTransactionType(type);
    transaction.setUnits(units);
    transaction.setTransactionTime(date.atTime(12, 0));
    return transaction;
  }
}
