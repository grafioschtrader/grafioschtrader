package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.model.msg.ExchangeSyncMsg.ExchangeSyncItem;
import grafioschtrader.rest.GTIntegrationTestContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** What an exchange sync offers to a peer and what it stores of the offer of a peer, against the test database. */
@GTIntegrationTestContext
@Transactional
class GTNetExchangeSyncIntegrationTest {

  @Autowired
  private GTNetExchangeSyncService service;
  @PersistenceContext
  private EntityManager em;

  @Test
  @DisplayName("Range and OHL percentage are those of the quotes, the range ends with the active period")
  void offersTheQualityOfTheQuotes() {
    List<Security> securities = securitiesWithQuotes(3);
    securities.forEach(security -> {
      security.setGtNetHistoricalSend(true);
      security.setGtNetLastpriceSend(true);
    });
    Security ended = securities.getFirst();
    List<Historyquote> endedQuotes = quotes(ended);
    ended.setActiveToDate(endedQuotes.get(9).getDate());
    endedQuotes.subList(0, 5).forEach(quote -> quote.setOpen(null));
    endedQuotes.get(5).setLow(0.0);
    em.flush();

    Map<String, ExchangeSyncItem> items = service.getAllExchangeItems().stream()
        .collect(Collectors.toMap(ExchangeSyncItem::getKey, Function.identity(), (a, _) -> a));

    assertThat(securities).hasSize(3).allSatisfy(security -> {
      ExchangeSyncItem item = items.get(security.getIsin() + ":" + security.getCurrency());
      List<Historyquote> quotes = quotes(security);
      long withOhl = quotes.stream()
          .filter(quote -> isSet(quote.getOpen()) && isSet(quote.getHigh()) && isSet(quote.getLow())).count();
      assertThat(item.ohlPercentage).isCloseTo(100.0 * withOhl / quotes.size(), within(0.0051));
      assertThat(item.historyMinDate).isEqualTo(quotes.getFirst().getDate().toString());
      assertThat(item.historyMaxDate)
          .isEqualTo((security == ended ? quotes.get(9) : quotes.getLast()).getDate().toString());
    });
  }

  @Test
  @DisplayName("An offer is created, updated and withdrawn per kind, the offer of another peer stays")
  void storesTheOfferOfAPeer() {
    List<Security> securities = securitiesWithQuotes(3);
    GNet peer = storedPeer("https://sync-peer.example");
    GNet other = storedPeer("https://sync-other.example");
    service.updateSupplierDetails(other, offers(securities, true, true, 50.0));
    service.updateSupplierDetails(peer, offers(securities, true, true, 10.0));
    clearSession();
    assertThat(stored(peer)).hasSize(6);

    List<ExchangeSyncItem> changed = new ArrayList<>(offers(securities.subList(0, 1), false, true, 99.5));
    changed.addAll(offers(securities.subList(1, 2), false, false, null));
    ExchangeSyncItem unknown = ExchangeSyncItem.forSecurity("XX0000000000", "CHF", true, true);
    changed.add(unknown);
    service.updateSupplierDetails(peer, changed);
    clearSession();

    Integer first = securities.get(0).getIdSecuritycurrency();
    Integer third = securities.get(2).getIdSecuritycurrency();
    assertThat(stored(peer)).containsExactlyInAnyOrder(first + "/1/99.5", third + "/0/null", third + "/1/10.0");
    assertThat(stored(other)).hasSize(6).contains(first + "/1/50.0");

    service.recreateSupplierDetails(peer, offers(securities.subList(1, 2), true, true, 77.0));
    clearSession();
    Integer second = securities.get(1).getIdSecuritycurrency();
    assertThat(stored(peer)).containsExactlyInAnyOrder(second + "/0/null", second + "/1/77.0");
    assertThat(stored(other)).hasSize(6);
  }

  private List<Historyquote> quotes(Security security) {
    return em.createQuery("SELECT h FROM Historyquote h WHERE h.idSecuritycurrency = ?1 ORDER BY h.date",
        Historyquote.class).setParameter(1, security.getIdSecuritycurrency()).getResultList();
  }

  private static boolean isSet(Double price) {
    return price != null && price != 0;
  }

  private void clearSession() {
    em.flush();
    em.clear();
  }

  private List<Security> securitiesWithQuotes(int count) {
    return em.createQuery("""
        SELECT s FROM Security s WHERE s.isin IS NOT NULL AND s.idTenantPrivate IS NULL
        AND (SELECT COUNT(h) FROM Historyquote h WHERE h.idSecuritycurrency = s.idSecuritycurrency) > 20
        ORDER BY s.idSecuritycurrency""", Security.class).setMaxResults(count).getResultList();
  }

  private static List<ExchangeSyncItem> offers(List<Security> securities, boolean lastprice, boolean history,
      Double ohlPercentage) {
    return securities.stream().map(security -> {
      ExchangeSyncItem item = ExchangeSyncItem.forSecurity(security.getIsin(), security.getCurrency(), lastprice,
          history);
      item.ohlPercentage = ohlPercentage;
      return item;
    }).toList();
  }

  /** The supplier details of a peer as "instrument/kind/OHL percentage". */
  @SuppressWarnings("unchecked")
  private List<String> stored(GNet peer) {
    return ((List<Object[]>) em.createNativeQuery("""
        SELECT d.id_entity, d.entity_kind + 0, h.ohl_percentage FROM g_net_supplier_detail d
        LEFT JOIN gt_net_supplier_detail_hist h ON h.id_g_net_supplier_detail = d.id_g_net_supplier_detail
        WHERE d.id_g_net = ?1""").setParameter(1, peer.getIdGNet()).getResultList()).stream()
        .map(row -> row[0] + "/" + row[1] + "/" + row[2]).toList();
  }

  private GNet storedPeer(String domain) {
    em.createNativeQuery("INSERT INTO g_net (domain_remote_name, time_zone) VALUES (?1, 'UTC')").setParameter(1, domain)
        .executeUpdate();
    GNet peer = new GNet();
    peer.setIdGNet(((Number) em.createNativeQuery("SELECT id_g_net FROM g_net WHERE domain_remote_name = ?1")
        .setParameter(1, domain).getSingleResult()).intValue());
    peer.setDomainRemoteName(domain);
    GNetConfig config = new GNetConfig();
    config.setIdGNet(peer.getIdGNet());
    em.persist(config);
    em.flush();
    peer.setGnetConfig(config);
    return peer;
  }
}
