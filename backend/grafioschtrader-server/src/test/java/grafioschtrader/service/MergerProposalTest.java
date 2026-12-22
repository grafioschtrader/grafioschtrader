package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.dto.MergerPreviewDto.Decision;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Transaction;
import grafioschtrader.service.MergerApplyService.Recognized;
import grafioschtrader.service.MergerApplyService.Trades;
import grafioschtrader.types.TransactionType;

/**
 * The proposed decision of one securities account of a merger: 100 old units, 97 successor units per 1250 old units, so
 * 7.76 successor units of which a bank delivers 7.
 */
class MergerProposalTest {

  private static final LocalDate ACTION_DATE = LocalDate.of(2021, 7, 21);
  private static final int ACCOUNT = 7;
  private static final double RATIO = 97.0 / 1250;
  private static final Security OLD = security(1);
  private static final Security SUCCESSOR = security(2);

  private int nextId = 100;

  @Test
  @DisplayName("Own sale of all old units and purchase of the successor on the same day: connect them")
  void recognizedSaleAndPurchaseAreLinked() {
    Transaction sale = trade(OLD, TransactionType.REDUCE, 100, ACTION_DATE);
    Transaction purchase = trade(SUCCESSOR, TransactionType.ACCUMULATE, 7, ACTION_DATE);
    var old = List.of(buy100(), sale);
    assertThat(decide(old, List.of(purchase), RATIO)).isEqualTo(Decision.LINK);
    Recognized recognized = recognize(old, List.of(purchase), RATIO);
    assertThat(recognized.sale()).isSameAs(sale);
    assertThat(recognized.purchase()).isSameAs(purchase);
  }

  @Test
  @DisplayName("Only the own sale was recorded: skip the account")
  void saleAloneIsSkipped() {
    var old = List.of(buy100(), trade(OLD, TransactionType.REDUCE, 100, ACTION_DATE.plusDays(2)));
    assertThat(decide(old, List.of(), RATIO)).isEqualTo(Decision.SKIP);
  }

  @Test
  @DisplayName("A partial sale of the old security on the action date blocks booking: skip the account")
  void partialSaleOnTheActionDateIsSkipped() {
    var old = List.of(buy100(), trade(OLD, TransactionType.REDUCE, 40, ACTION_DATE));
    assertThat(decide(old, List.of(), RATIO)).isEqualTo(Decision.SKIP);
  }

  @Test
  @DisplayName("A security transfer in the window is no own recording of the merger: book")
  void transferInTheWindowIsNoRecording() {
    Transaction transferIn = trade(OLD, TransactionType.ACCUMULATE, 100, ACTION_DATE.minusDays(3));
    transferIn.setIdSecurityTransfer(5);
    assertThat(decide(List.of(transferIn), List.of(), RATIO)).isEqualTo(Decision.BOOK);
  }

  @Test
  @DisplayName("No own booking around the action date: book")
  void noCandidateIsBooked() {
    assertThat(decide(List.of(buy100()), List.of(), RATIO)).isEqualTo(Decision.BOOK);
  }

  @Test
  @DisplayName("A cash-only merger links the own sale alone")
  void cashOnlyLinksTheSale() {
    var old = List.of(buy100(), trade(OLD, TransactionType.REDUCE, 100, ACTION_DATE));
    assertThat(decide(old, List.of(), 0)).isEqualTo(Decision.LINK);
  }

  @Test
  @DisplayName("A system booking or a connected booking is never linked")
  void systemOrConnectedBookingIsNotRecognized() {
    Transaction systemSale = trade(OLD, TransactionType.REDUCE, 100, ACTION_DATE);
    systemSale.setNote("System-Created");
    Transaction connectedPurchase = trade(SUCCESSOR, TransactionType.ACCUMULATE, 7, ACTION_DATE);
    connectedPurchase.setConnectedIdTransaction(1);
    var old = List.of(buy100(), systemSale);
    assertThat(recognize(old, List.of(connectedPurchase), RATIO).sale()).isNull();
    assertThat(decide(old, List.of(connectedPurchase), RATIO)).isEqualTo(Decision.SKIP);
  }

  private Decision decide(List<Transaction> old, List<Transaction> successor, double ratio) {
    Recognized recognized = recognize(old, successor, ratio);
    return MergerApplyService.proposal(recognized, ratio > 0,
        MergerApplyService.saleOnOrAfter(old, ACCOUNT, ACTION_DATE));
  }

  private static Recognized recognize(List<Transaction> old, List<Transaction> successor, double ratio) {
    Trades trades = new Trades(old, List.of(), successor, List.of());
    return MergerApplyService.recognize(SpinOffApplyService.candidates(old, ACCOUNT, ACTION_DATE),
        SpinOffApplyService.candidates(successor, ACCOUNT, ACTION_DATE), 100, ratio, trades, ACTION_DATE);
  }

  private Transaction buy100() {
    return trade(OLD, TransactionType.ACCUMULATE, 100, ACTION_DATE.minusYears(1));
  }

  private Transaction trade(Security security, TransactionType type, double units, LocalDate date) {
    Transaction t = new Transaction();
    t.setIdTransaction(nextId++);
    t.setSecuritycurrency(security);
    t.setTransactionType(type);
    t.setUnits(units);
    t.setIdSecurityaccount(ACCOUNT);
    t.setTransactionTime(date.atTime(10, 0));
    return t;
  }

  private static Security security(int id) {
    Security s = new Security();
    s.setIdSecuritycurrency(id);
    s.setCurrency("USD");
    return s;
  }
}
