package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Transaction;
import grafioschtrader.types.TransactionType;

/**
 * An ISIN change ends the old security when no securities account holds it at the end of the action date. The rule
 * reads the remaining units the way the booking of the change does.
 */
class SecurityActionOldSecurityEndTest {

  private static final LocalDate ACTION_DATE = LocalDate.of(2020, 3, 2);

  private static Transaction transaction(int idSecurityaccount, TransactionType type, double units, LocalDate date) {
    Transaction transaction = new Transaction();
    transaction.setIdSecurityaccount(idSecurityaccount);
    transaction.setTransactionType(type);
    transaction.setUnits(units);
    transaction.setTransactionTime(LocalDateTime.of(date, LocalTime.of(6, 0)));
    return transaction;
  }

  @Test
  @DisplayName("Positions sold before the action date leave nothing to carry over")
  void soldBeforeActionDate() {
    List<Transaction> transactions = List.of(transaction(1, TransactionType.ACCUMULATE, 100, LocalDate.of(2009, 9, 17)),
        transaction(1, TransactionType.REDUCE, 100, LocalDate.of(2010, 8, 5)),
        transaction(2, TransactionType.ACCUMULATE, 50, LocalDate.of(2009, 9, 17)),
        transaction(2, TransactionType.DIVIDEND, 50, LocalDate.of(2010, 1, 5)),
        transaction(2, TransactionType.REDUCE, 50, LocalDate.of(2010, 8, 5)));

    assertThat(SecurityActionService.remainingUnitsByAccount(transactions, List.of(), ACTION_DATE, Set.of())).isEmpty();
  }

  @Test
  @DisplayName("One account still holding units keeps the old security active; a later sale does not count")
  void stillHeldOnActionDate() {
    List<Transaction> transactions = List.of(transaction(1, TransactionType.ACCUMULATE, 100, LocalDate.of(2009, 9, 17)),
        transaction(1, TransactionType.REDUCE, 100, LocalDate.of(2010, 8, 5)),
        transaction(2, TransactionType.ACCUMULATE, 30, LocalDate.of(2019, 5, 2)),
        transaction(2, TransactionType.REDUCE, 30, ACTION_DATE.plusDays(1)));

    assertThat(SecurityActionService.remainingUnitsByAccount(transactions, List.of(), ACTION_DATE, Set.of()))
        .containsOnlyKeys(2);
  }
}
