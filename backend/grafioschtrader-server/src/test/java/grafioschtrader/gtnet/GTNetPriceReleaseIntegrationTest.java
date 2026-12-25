package grafioschtrader.gtnet;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfigEntity;
import grafiosch.entities.GNetEntity;
import grafiosch.gnet.AcceptRequestTypes;
import grafiosch.gnet.GNetServerStateTypes;
import grafiosch.gnet.handler.GNetMessageContext;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafioschtrader.entities.GTNetHistoryquote;
import grafioschtrader.entities.GTNetInstrumentSecurity;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.handler.impl.HistoryquotePushHandler;
import grafioschtrader.gtnet.handler.impl.historyquote.OpenHistoryquoteQueryStrategy;
import grafioschtrader.gtnet.handler.impl.historyquote.PushOpenHistoryquoteQueryStrategy;
import grafioschtrader.gtnet.handler.impl.lastprice.OpenLastpriceQueryStrategy;
import grafioschtrader.gtnet.m2m.model.HistoryquoteRecordDTO;
import grafioschtrader.gtnet.m2m.model.InstrumentHistoryquoteDTO;
import grafioschtrader.gtnet.m2m.model.InstrumentPriceDTO;
import grafioschtrader.gtnet.model.msg.HistoryquoteExchangeMsg;
import grafioschtrader.repository.GTNetHistoryquoteJpaRepository;
import grafioschtrader.repository.GTNetInstrumentSecurityJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import tools.jackson.databind.ObjectMapper;

/**
 * The supplying side of the GTNet price exchange against the price history of the test database: which prices a peer
 * gets, and which prices of a peer are stored. Every change is rolled back.
 */
@GTIntegrationTestContext
@Transactional
class GTNetPriceReleaseIntegrationTest {

  /** A Saturday without a price in the test data, so that a pushed price is new. */
  private static final LocalDate MISSING_DAY = LocalDate.of(2000, 1, 8);

  @Autowired
  private OpenHistoryquoteQueryStrategy openStrategy;
  @Autowired
  private PushOpenHistoryquoteQueryStrategy pushOpenStrategy;
  @Autowired
  private OpenLastpriceQueryStrategy openLastpriceStrategy;
  @Autowired
  private HistoryquotePushHandler pushHandler;
  @Autowired
  private HistoryquoteJpaRepository historyquotes;
  @Autowired
  private GTNetHistoryquoteJpaRepository poolHistoryquotes;
  @Autowired
  private GTNetInstrumentSecurityJpaRepository poolSecurities;
  @Autowired
  private ObjectMapper objectMapper;
  @PersistenceContext
  private EntityManager em;

  private List<Security> securities;

  @BeforeEach
  void loadSecuritiesWithLongHistory() {
    List<Integer> ids = em.createQuery("""
        SELECT h.idSecuritycurrency FROM Historyquote h, Security s
        WHERE s.idSecuritycurrency = h.idSecuritycurrency AND s.isin IS NOT NULL AND s.idTenantPrivate IS NULL
        GROUP BY h.idSecuritycurrency HAVING COUNT(h) > 3000 ORDER BY h.idSecuritycurrency""", Integer.class)
        .setMaxResults(2).getResultList();
    assertThat(ids).hasSize(2);
    securities = ids.stream().map(id -> em.find(Security.class, id)).toList();
  }

  @Test
  @DisplayName("A request over years is answered completely, also beside a request for the last days")
  void olderPeriodsAreComplete() {
    Security longPeriod = securities.get(0);
    Security recent = securities.get(1);
    List<Historyquote> stored = historyquotes.findByIdSecuritycurrencyAndDateBetweenOrderByDate(
        longPeriod.getIdSecuritycurrency(), LocalDate.of(2015, 1, 1), LocalDate.now());
    assertThat(stored).hasSizeGreaterThan(1000);
    LocalDate singleDay = stored.get(200).getDate();
    var request = List.of(request(longPeriod, LocalDate.of(2015, 1, 1), LocalDate.now()),
        request(recent, LocalDate.now().minusDays(5), LocalDate.now()));
    Set<Integer> sendable = Set.of(longPeriod.getIdSecuritycurrency(), recent.getIdSecuritycurrency());

    assertThat(answerFor(longPeriod, openStrategy.querySecurities(request, sendable)).getRecordCount())
        .isEqualTo(stored.size());
    assertThat(openStrategy.querySecurities(List.of(request(longPeriod, singleDay, singleDay)), sendable).getFirst()
        .getRecords()).extracting(HistoryquoteRecordDTO::getClose).containsExactly(stored.get(200).getClose());

    poolSecurities.findOrCreateInstrument(longPeriod.getIsin(), longPeriod.getCurrency());
    assertThat(answerFor(longPeriod, pushOpenStrategy.querySecurities(request, sendable)).getRecordCount())
        .isEqualTo(stored.size());
  }

  @Test
  @DisplayName("Without any send flag neither mode releases the own history, a pool still serves its own prices")
  void emptySendListReleasesNothing() {
    Security security = securities.get(0);
    var request = List.of(request(security, LocalDate.of(2000, 1, 1), LocalDate.now()));

    assertThat(openStrategy.querySecurities(request, Set.of())).noneMatch(dto -> dto.getRecordCount() > 0);

    GTNetInstrumentSecurity instrument = poolSecurities.findOrCreateInstrument(security.getIsin(),
        security.getCurrency());
    assertThat(pushOpenStrategy.querySecurities(request, Set.of())).isEmpty();
    GTNetHistoryquote ofAPeer = new GTNetHistoryquote();
    ofAPeer.setGtNetInstrument(instrument);
    ofAPeer.setDate(MISSING_DAY);
    ofAPeer.setClose(12.5);
    poolHistoryquotes.save(ofAPeer);
    assertThat(pushOpenStrategy.querySecurities(request, Set.of()).getFirst().getRecords())
        .extracting(HistoryquoteRecordDTO::getClose).containsExactly(12.5);
  }

  @Test
  @DisplayName("A price within a request updates only an instrument that receives intraday prices")
  void requestPriceNeedsTheReceiveFlag() {
    Security security = securities.get(0);
    LocalDateTime old = LocalDateTime.of(2026, 1, 5, 10, 0);
    security.setSTimestamp(old);
    security.setSLast(100d);
    security.setSHigh(105d);
    security.setGtNetLastpriceRecv(false);
    em.flush();
    InstrumentPriceDTO price = InstrumentPriceDTO.forKey(security.getIsin(), security.getCurrency(), null);
    price.setTimestamp(old.plusHours(1));
    price.setLast(120d);

    openLastpriceStrategy.querySecurities(List.of(price), Set.of(), null);
    assertThat(security.getSLast()).isEqualTo(100d);
    assertThat(security.getSTimestamp()).isEqualTo(old);

    security.setGtNetLastpriceRecv(true);
    em.flush();
    openLastpriceStrategy.querySecurities(List.of(price), Set.of(), null);
    assertThat(security.getSLast()).isEqualTo(120d);
    assertThat(security.getSHigh()).isNull();

    price.setTimestamp(null);
    price.setLast(null);
    assertThat(openLastpriceStrategy.querySecurities(List.of(price), Set.of(), null)).isEmpty();
    assertThat(openLastpriceStrategy.querySecurities(List.of(price), Set.of(security.getIdSecuritycurrency()), null))
        .extracting(InstrumentPriceDTO::getLast).containsExactly(120d);
  }

  @Test
  @DisplayName("A push reaches the own history only with the receive flag and a pool only in push open mode")
  void pushIsRoutedByFlagAndMode() throws Exception {
    Security security = securities.get(0);
    security.setGtNetHistoricalRecv(false);
    em.flush();

    push(security, AcceptRequestTypes.AC_OPEN, 50);
    assertThat(ownClose(security)).isNull();
    assertThat(poolSecurities.findByIsinAndCurrency(security.getIsin(), security.getCurrency())).isEmpty();

    push(security, AcceptRequestTypes.AC_PUSH_OPEN, 51);
    assertThat(ownClose(security)).isNull();
    assertThat(poolHistoryquotes.findByInstrumentId(poolSecurities
        .findByIsinAndCurrency(security.getIsin(), security.getCurrency()).orElseThrow().getIdGtNetInstrument()))
        .extracting(GTNetHistoryquote::getClose).containsExactly(51d);

    security.setGtNetHistoricalRecv(true);
    em.flush();
    push(security, AcceptRequestTypes.AC_OPEN, 52);
    assertThat(ownClose(security)).isEqualTo(52d);
  }

  private Double ownClose(Security security) {
    return historyquotes.findByIdSecuritycurrencyAndDate(security.getIdSecuritycurrency(), MISSING_DAY)
        .map(Historyquote::getClose).orElse(null);
  }

  /** Delivers one closing price for {@link #MISSING_DAY} the way the M2M endpoint hands a push to its handler. */
  private void push(Security security, AcceptRequestTypes ownMode, double close) throws Exception {
    InstrumentHistoryquoteDTO dto = request(security, MISSING_DAY, MISSING_DAY);
    dto.setRecords(List.of(new HistoryquoteRecordDTO(MISSING_DAY, null, null, null, close, null)));
    MessageEnvelope envelope = new MessageEnvelope();
    envelope.messageCode = GTNetMessageCodeType.GT_NET_HISTORYQUOTE_PUSH_SEL_C.getValue();
    envelope.timestamp = LocalDateTime.now();
    envelope.sourceDomain = "https://push-peer.example";
    envelope.payload = objectMapper.valueToTree(HistoryquoteExchangeMsg.forRequest(List.of(dto), null));

    GNet own = new GNet();
    own.setIdGNet(1);
    own.setDomainRemoteName("https://own.example");
    GNetEntity ownHistory = own.getOrCreateEntityByKind(GTNetExchangeKindType.HISTORICAL_PRICES.getValue());
    ownHistory.setAcceptRequest(ownMode);
    ownHistory.setServerState(GNetServerStateTypes.SS_OPEN);
    pushHandler.handle(new GNetMessageContext(own, storedPeer(), envelope, List.of(), objectMapper));
    em.flush();
  }

  /** The peer is a stored row, because the received message refers to it, with an accepted exchange of this kind. */
  private GNet storedPeer() {
    em.createNativeQuery("""
        INSERT IGNORE INTO g_net (domain_remote_name, time_zone) VALUES ('https://push-peer.example', 'UTC')""")
        .executeUpdate();
    GNet peer = new GNet();
    peer.setIdGNet(((Number) em
        .createNativeQuery("SELECT id_g_net FROM g_net WHERE domain_remote_name = 'https://push-peer.example'")
        .getSingleResult()).intValue());
    peer.setDomainRemoteName("https://push-peer.example");
    GNetConfigEntity grant = new GNetConfigEntity();
    grant.setExchange(true);
    peer.getOrCreateEntityByKind(GTNetExchangeKindType.HISTORICAL_PRICES.getValue()).setGnetConfigEntity(grant);
    return peer;
  }

  private static InstrumentHistoryquoteDTO request(Security security, LocalDate from, LocalDate to) {
    return InstrumentHistoryquoteDTO.forSecurityRequest(security.getIsin(), security.getCurrency(), from, to);
  }

  private static InstrumentHistoryquoteDTO answerFor(Security security, List<InstrumentHistoryquoteDTO> answers) {
    return answers.stream().filter(dto -> security.getIsin().equals(dto.getIsin())).findFirst().orElseThrow();
  }
}
