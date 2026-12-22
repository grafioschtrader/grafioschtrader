package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Transaction;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.TransactionType;

/**
 * Which system actions the view of the security actions offers a tenant to apply: those that change the tenant's
 * bookings, and not every action on a security the tenant once traded.
 */
class SecurityActionAffectedTest {

  private static final LocalDate ACTION_DATE = LocalDate.of(2023, 10, 23);
  private static final Security OLD = new Security();

  @Test
  @DisplayName("A position held into the action date concerns the tenant; one sold out before does not")
  void heldVersusSoldOut() {
    SecurityAction isinChange = action(SecurityActionType.ISIN_CHANGE);
    List<Transaction> held = List.of(tx(TransactionType.ACCUMULATE, 10, "2022-03-01"));
    List<Transaction> soldOut = List.of(tx(TransactionType.ACCUMULATE, 10, "2022-03-01"),
        tx(TransactionType.REDUCE, 10, "2023-05-15"));

    assertThat(SecurityActionService.affectsTenant(isinChange, held, List.of())).isTrue();
    assertThat(SecurityActionService.affectsTenant(isinChange, soldOut, List.of())).isFalse();
    assertThat(SecurityActionService.affectsTenant(action(SecurityActionType.SPIN_OFF), soldOut, List.of())).isFalse();
  }

  @Test
  @DisplayName("A merger concerns a tenant that held the old security into the action date, not one sold out before")
  void mergerFollowsTheEntitlement() {
    SecurityAction merger = action(SecurityActionType.MERGER);
    List<Transaction> held = List.of(tx(TransactionType.ACCUMULATE, 100, "2021-01-04"));
    List<Transaction> soldOut = List.of(tx(TransactionType.ACCUMULATE, 100, "2021-01-04"),
        tx(TransactionType.REDUCE, 100, "2023-10-20"));

    assertThat(SecurityActionService.affectsTenant(merger, held, List.of())).isTrue();
    assertThat(SecurityActionService.affectsTenant(merger, soldOut, List.of())).isFalse();
  }

  @Test
  @DisplayName("A purchase on the action date concerns an ISIN change, but carries no spin-off entitlement")
  void purchaseOnActionDate() {
    List<Transaction> boughtOnActionDate = List.of(tx(TransactionType.ACCUMULATE, 10, "2023-10-23"));

    assertThat(
        SecurityActionService.affectsTenant(action(SecurityActionType.ISIN_CHANGE), boughtOnActionDate, List.of()))
            .isTrue();
    assertThat(SecurityActionService.affectsTenant(action(SecurityActionType.SPIN_OFF), boughtOnActionDate, List.of()))
        .isFalse();
  }

  @Test
  @DisplayName("Transactions after the action date concern an ISIN change, which moves them to the new security")
  void transactionsAfterActionDate() {
    List<Transaction> boughtAfter = List.of(tx(TransactionType.ACCUMULATE, 5, "2023-11-02"));

    assertThat(SecurityActionService.affectsTenant(action(SecurityActionType.ISIN_CHANGE), boughtAfter, List.of()))
        .isTrue();
    assertThat(SecurityActionService.affectsTenant(action(SecurityActionType.SPIN_OFF), boughtAfter, List.of()))
        .isFalse();
  }

  @Test
  @DisplayName("Units sold after a split are counted in the split basis, so a remaining position is still found")
  void splitBetweenPurchaseAndSale() {
    Securitysplit split = new Securitysplit(null, LocalDate.of(2023, 1, 10), 1, 2, CreateType.CONNECTOR_CREATED);
    // 10 bought, split 1:2 gives 20, 15 sold: 5 remain although the raw units sum to -5
    List<Transaction> trades = List.of(tx(TransactionType.ACCUMULATE, 10, "2022-03-01"),
        tx(TransactionType.REDUCE, 15, "2023-05-15"));

    assertThat(SecurityActionService.affectsTenant(action(SecurityActionType.SPIN_OFF), trades, List.of(split)))
        .isTrue();
  }

  private static SecurityAction action(SecurityActionType type) {
    SecurityAction action = new SecurityAction();
    action.setActionType(type);
    action.setActionDate(ACTION_DATE);
    action.setSecurityOld(OLD);
    return action;
  }

  private static Transaction tx(TransactionType type, double units, String date) {
    return new Transaction(3, null, OLD, units, 100.0, type, null, null, null, LocalDate.parse(date).atTime(12, 0),
        null);
  }
}
