package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.Transaction;
import grafioschtrader.types.TransactionType;

/**
 * Reversing an ISIN change releases the pair the user entered, which applying it had linked to the application, and
 * leaves every other transaction of the application to the reversal steps that follow.
 */
class SecurityActionUserPairTest {

  private static final int ID_OLD = 1;
  private static final int ID_NEW = 2;
  private static final int APP = 7;

  @Test
  @DisplayName("Only the user's pair of old sale and new purchase loses application and link")
  void releaseUserPair() {
    Security oldSecurity = security(ID_OLD);
    Security newSecurity = security(ID_NEW);
    Transaction userSell = tx(10, oldSecurity, TransactionType.REDUCE, null);
    Transaction userBuy = tx(11, newSecurity, TransactionType.ACCUMULATE, null);
    link(userSell, userBuy);
    Transaction systemSell = tx(20, oldSecurity, TransactionType.REDUCE, IsinChangePairDetector.SYSTEM_CREATED);
    Transaction systemBuy = tx(21, newSecurity, TransactionType.ACCUMULATE, IsinChangePairDetector.SYSTEM_CREATED);
    link(systemSell, systemBuy);
    Transaction reassignedSale = tx(30, newSecurity, TransactionType.REDUCE, null);
    Transaction marginOpen = tx(40, newSecurity, TransactionType.ACCUMULATE, null);
    Transaction marginClose = tx(41, newSecurity, TransactionType.REDUCE, null);
    marginClose.setConnectedIdTransaction(marginOpen.getIdTransaction());

    List<Transaction> released = IsinChangeApplyService.releaseUserPairs(
        List.of(userSell, userBuy, systemSell, systemBuy, reassignedSale, marginOpen, marginClose), ID_OLD);

    assertThat(released).containsExactlyInAnyOrder(userSell, userBuy);
    assertThat(List.of(userSell, userBuy)).allSatisfy(t -> {
      assertThat(t.getIdSecurityActionApp()).isNull();
      assertThat(t.getConnectedIdTransaction()).isNull();
    });
    assertThat(systemSell.getConnectedIdTransaction()).isEqualTo(systemBuy.getIdTransaction());
    assertThat(marginClose.getConnectedIdTransaction()).isEqualTo(marginOpen.getIdTransaction());
    assertThat(marginClose.getIdSecurityActionApp()).isEqualTo(APP);
  }

  private static void link(Transaction sell, Transaction buy) {
    sell.setConnectedIdTransaction(buy.getIdTransaction());
    buy.setConnectedIdTransaction(sell.getIdTransaction());
  }

  private static Security security(int id) {
    Security security = new Security();
    security.setIdSecuritycurrency(id);
    return security;
  }

  private static Transaction tx(int id, Security security, TransactionType type, String note) {
    Transaction transaction = new Transaction(5, null, security, 1.0, 1.0, type, null, null, null,
        LocalDateTime.of(2025, 6, 2, 12, 0), null);
    transaction.setIdTransaction(id);
    transaction.setIdSecurityActionApp(APP);
    transaction.setNote(note);
    return transaction;
  }
}
