package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.entities.GNet;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.m2m.model.HistoryquoteRecordDTO;
import grafioschtrader.gtnet.m2m.model.InstrumentHistoryquoteDTO;
import grafioschtrader.gtnet.m2m.model.InstrumentPriceDTO;
import grafioschtrader.gtnet.model.msg.HistoryquoteExchangeMsg;
import grafioschtrader.gtnet.model.msg.LastpriceExchangeMsg;
import grafioschtrader.priceupdate.historyquote.SecurityCurrencyMaxHistoryquoteData;

/**
 * What a peer sends is used only as far as this peer was asked for it, and what leaves with a request or a push is
 * limited to instruments with the send flag.
 */
class PeerAnswerBindingTest {

  private static final LocalDate MONDAY = LocalDate.of(2026, 12, 14);
  private static final LocalDateTime NOON = LocalDateTime.of(2026, 12, 18, 12, 0);

  @Test
  @DisplayName("Of a historical answer only the requested instrument and period fill the exchange set")
  void historicalAnswerIsLimitedToTheRequest() {
    var exchangeSet = new HistoryquoteExchangeSet<Security>();
    Security asked = security("CH0000000001");
    Security notAsked = security("CH0000000002");
    exchangeSet.addInstrument(missingFrom(asked), MONDAY, MONDAY.plusDays(2), MONDAY.plusDays(1));
    exchangeSet.addInstrument(missingFrom(notAsked), MONDAY, MONDAY.plusDays(2), MONDAY.plusDays(1));
    var request = HistoryquoteExchangeMsg.forRequest(
        List.of(InstrumentHistoryquoteDTO.forSecurityRequest("CH0000000001", "CHF", MONDAY, MONDAY.plusDays(2))), null);
    var wanted = InstrumentHistoryquoteDTO.forSecurityWantToReceive("CH0000000002", "CHF", MONDAY);
    var response = HistoryquoteExchangeMsg.forRequest(List.of(
        answer("CH0000000002", close(MONDAY, 7)), answer("CH0000000001", close(MONDAY.minusDays(1), 99),
            close(MONDAY, 100), close(MONDAY, 55), close(MONDAY.plusDays(1), 101), close(MONDAY.plusDays(3), 103)),
        wanted), null);

    assertThat(exchangeSet.processResponse(request, response, peer())).isEqualTo(1);

    assertThat(exchangeSet.getReceivedData(asked).getRecords()).extracting(HistoryquoteRecordDTO::getClose)
        .containsExactly(100d, 101d);
    assertThat(exchangeSet.getReceivedData(notAsked)).isNull();
    assertThat(exchangeSet.getUnfilledCount()).isEqualTo(1);
    assertThat(exchangeSet.getWantToReceiveMap()).isEmpty();
  }

  @Test
  @DisplayName("An answer without any requested date leaves the instrument to the next supplier")
  void answerOutsideThePeriodDoesNotFill() {
    var exchangeSet = new HistoryquoteExchangeSet<Security>();
    exchangeSet.addInstrument(missingFrom(security("CH0000000001")), MONDAY, MONDAY.plusDays(2), MONDAY.plusDays(1));
    var request = HistoryquoteExchangeMsg.forRequest(exchangeSet.getUnfilledSecurityDTOs(), null);
    var response = HistoryquoteExchangeMsg.forRequest(List.of(answer("CH0000000001", close(MONDAY.plusDays(3), 103))),
        null);

    assertThat(exchangeSet.processResponse(request, response, peer())).isZero();
    assertThat(exchangeSet.getUnfilledCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("A supplier without the newest day leaves only the missing days to the next one")
  void olderAnswerIsCompletedByTheNextSupplier() {
    var exchangeSet = new HistoryquoteExchangeSet<Security>();
    Security security = security("CH0000000001");
    exchangeSet.addInstrument(missingFrom(security), MONDAY, MONDAY.plusDays(2), MONDAY.plusDays(1));
    var first = HistoryquoteExchangeMsg.forRequest(exchangeSet.getUnfilledSecurityDTOs(), null);
    exchangeSet.processResponse(first,
        HistoryquoteExchangeMsg.forRequest(List.of(answer("CH0000000001", close(MONDAY, 100))), null), peer());

    assertThat(exchangeSet.allFilled()).isFalse();
    assertThat(exchangeSet.getUnfilledInstruments()).isEmpty();
    var second = HistoryquoteExchangeMsg.forRequest(exchangeSet.getUnfilledSecurityDTOs(), null);
    assertThat(second.securities.getFirst().getFromDate()).isEqualTo(MONDAY.plusDays(1));

    exchangeSet.processResponse(second,
        HistoryquoteExchangeMsg.forRequest(List.of(answer("CH0000000001", close(MONDAY.plusDays(1), 101))), null),
        peer());
    assertThat(exchangeSet.allFilled()).isTrue();
    assertThat(exchangeSet.getReceivedData(security).getRecords()).extracting(HistoryquoteRecordDTO::getClose)
        .containsExactly(100d, 101d);
  }

  @Test
  @DisplayName("The import of a security never takes over the prices of another one")
  void importTakesOnlyTheRequestedSecurity() {
    Security security = security("CH0000000001");
    var request = InstrumentHistoryquoteDTO.forSecurityRequest("CH0000000001", "CHF", MONDAY, MONDAY.plusDays(2));
    var response = HistoryquoteExchangeMsg.forRequest(
        List.of(answer("CH0000000002", close(MONDAY, 7)), answer("CH0000000001", close(MONDAY.plusDays(1), 101))),
        null);

    assertThat(GTNetHistoricalImportService.toHistoryquotes(security, request, response))
        .extracting(Historyquote::getClose).containsExactly(101d);
  }

  @Test
  @DisplayName("The import of a security leaves out the prices of its predecessor before the active-from date")
  void importStartsAtTheActiveFromDate() {
    Security security = security("CH0000000001");
    security.setActiveFromDate(MONDAY);
    var before = new Historyquote();
    before.setDate(MONDAY.minusDays(1));
    var first = new Historyquote();
    first.setDate(MONDAY);

    assertThat(GTNetHistoricalImportService.fromActiveDate(security, List.of(before, first))).containsExactly(first);
    assertThat(GTNetHistoricalImportService.fromActiveDate(security, null)).isEmpty();
  }

  @Test
  @DisplayName("A price of a peer replaces the whole intraday state, not only the last price")
  void intradayPriceReplacesTheOldDay() {
    Security security = security("CH0000000001");
    security.setSTimestamp(NOON.minusDays(1));
    security.setSLast(100d);
    security.setSHigh(105d);
    security.setSVolume(4000L);
    security.setSPrevClose(98d);
    security.setSChangePercentage(2d);
    InstrumentExchangeSet exchangeSet = exchangeSet(security);
    var request = LastpriceExchangeMsg.forRequest(exchangeSet.getUnfilledSecurityDTOs(), null, NOON.minusHours(1));
    InstrumentPriceDTO price = price("CH0000000001", NOON, 120d);
    price.setLow(118d);

    assertThat(exchangeSet.processResponse(request, LastpriceExchangeMsg.forRequest(List.of(price), null)))
        .isEqualTo(1);

    assertThat(security.getSLast()).isEqualTo(120d);
    assertThat(security.getSLow()).isEqualTo(118d);
    assertThat(security.getSTimestamp()).isEqualTo(NOON);
    assertThat(security.getSHigh()).isNull();
    assertThat(security.getSVolume()).isNull();
    assertThat(security.getSPrevClose()).isNull();
    assertThat(security.getSChangePercentage()).isNull();
  }

  @Test
  @DisplayName("Unrequested, stale and empty intraday prices leave the instrument unchanged and open")
  void unusableIntradayPricesAreIgnored() {
    Security security = security("CH0000000001");
    security.setSTimestamp(NOON.minusDays(1));
    security.setSLast(100d);
    InstrumentExchangeSet exchangeSet = exchangeSet(security);
    var request = LastpriceExchangeMsg.forRequest(exchangeSet.getUnfilledSecurityDTOs(), null, NOON.minusHours(1));
    var other = LastpriceExchangeMsg.forRequest(List.of(InstrumentPriceDTO.forKey("CH0000000002", "CHF", null)), null);

    exchangeSet.processResponse(other,
        LastpriceExchangeMsg.forRequest(List.of(price("CH0000000001", NOON, 120d)), null));
    exchangeSet.processResponse(request,
        LastpriceExchangeMsg.forRequest(List.of(price("CH0000000001", NOON.minusHours(2), 120d)), null));
    exchangeSet.processResponse(request,
        LastpriceExchangeMsg.forRequest(List.of(price("CH0000000001", NOON, null)), null));

    assertThat(security.getSLast()).isEqualTo(100d);
    assertThat(security.getSTimestamp()).isEqualTo(NOON.minusDays(1));
    assertThat(exchangeSet.getUnfilledSecurities()).containsExactly(security);
  }

  @Test
  @DisplayName("Only instruments with the send flag carry their price in a request or a push, private ones never")
  void onlySendableIntradayPricesLeave() {
    Security sent = priced("CH0000000001", true, null);
    Security receiveOnly = priced("CH0000000002", false, null);
    Security ofATenant = priced("CH0000000003", true, 7);

    assertThat(new PushOpenServerContext().getPricesToPushForServer(peer(), List.of(sent, receiveOnly, ofATenant),
        List.of()).securities).extracting(InstrumentPriceDTO::getIsin).containsExactly("CH0000000001");

    assertThat(exchangeSet(sent).getUnfilledSecurityDTOs().getFirst().getLast()).isEqualTo(100d);
    InstrumentPriceDTO keyOnly = exchangeSet(receiveOnly).getUnfilledSecurityDTOs().getFirst();
    assertThat(keyOnly.getKey()).isEqualTo("CH0000000002:CHF");
    assertThat(keyOnly.getLast()).isNull();
    assertThat(keyOnly.getTimestamp()).isNull();
  }

  private static InstrumentExchangeSet exchangeSet(Security security) {
    var exchangeSet = new InstrumentExchangeSet();
    exchangeSet.addSecurity(security);
    return exchangeSet;
  }

  private static Security security(String isin) {
    Security security = new Security();
    security.setIsin(isin);
    security.setCurrency("CHF");
    return security;
  }

  private static Security priced(String isin, boolean send, Integer idTenantPrivate) {
    Security security = security(isin);
    security.setGtNetLastpriceSend(send);
    security.setIdTenantPrivate(idTenantPrivate);
    security.setSTimestamp(NOON);
    security.setSLast(100d);
    return security;
  }

  private static InstrumentPriceDTO price(String isin, LocalDateTime timestamp, Double last) {
    InstrumentPriceDTO price = InstrumentPriceDTO.forKey(isin, "CHF", null);
    price.setTimestamp(timestamp);
    price.setLast(last);
    return price;
  }

  private static InstrumentHistoryquoteDTO answer(String isin, HistoryquoteRecordDTO... records) {
    var answer = InstrumentHistoryquoteDTO.forSecurityRequest(isin, "CHF", MONDAY, MONDAY.plusDays(2));
    answer.setRecords(List.of(records));
    return answer;
  }

  private static HistoryquoteRecordDTO close(LocalDate date, double close) {
    return new HistoryquoteRecordDTO(date, null, null, null, close, null);
  }

  private static GNet peer() {
    GNet peer = new GNet();
    peer.setIdGNet(2);
    peer.setDomainRemoteName("https://peer.example");
    return peer;
  }

  private static SecurityCurrencyMaxHistoryquoteData<Security> missingFrom(Security security) {
    return new SecurityCurrencyMaxHistoryquoteData<>() {
      @Override
      public Security getSecurityCurrency() {
        return security;
      }

      @Override
      public LocalDate getDate() {
        return MONDAY.minusDays(1);
      }
    };
  }
}
