package grafioschtrader.instrument.lookup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafioschtrader.connector.instrument.generic.CashChFund;
import grafioschtrader.connector.securitysearch.FixtureHttpServer;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.priceupdate.historyquote.HistoryquoteThruConnector;
import grafioschtrader.priceupdate.historyquote.IHistoryquoteEntityAccess;
import grafioschtrader.priceupdate.intraday.IIntradayEntityAccess;
import grafioschtrader.priceupdate.intraday.IntradayThruConnector;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.DistributionFrequency;
import grafioschtrader.types.SpecialInvestmentInstruments;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import tools.jackson.databind.json.JsonMapper;

/** The conditional claim and the two timestamps must survive independent transactions. */
@GTIntegrationTestContext
class CashChFundIntegrationTest {
  @Autowired
  private SecurityJpaRepository repository;
  @Autowired
  private GlobalparametersService parameters;
  @Autowired
  private IIntradayEntityAccess<Security> intradayAccess;
  @Autowired
  private IHistoryquoteEntityAccess<Security> historyAccess;
  @Autowired
  private PlatformTransactionManager transactionManager;
  @Autowired
  private JsonMapper mapper;
  @PersistenceContext
  private EntityManager em;

  private Integer createFund() {
    Assetclass fundClass = em.createQuery("SELECT a FROM Assetclass a", Assetclass.class).getResultStream()
        .filter(a -> a.getCategoryType() != AssetclassType.REAL_ESTATE
            && a.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.MUTUAL_FUND)
        .findFirst().orElseThrow();
    Stockexchange exchange = em.createQuery("SELECT e FROM Stockexchange e", Stockexchange.class).getResultStream()
        .filter(e -> CashChFund.eligible(CashChFundTest.ISIN, "CHF", e, fundClass.getCategoryType(),
            fundClass.getSpecialInvestmentInstrument()))
        .findFirst().orElseThrow();
    Security fund = new Security("Test Swiss fund NAV", "CHF", fundClass, exchange, LocalDate.of(2020, 1, 1),
        LocalDate.of(2099, 12, 31), DistributionFrequency.DF_NONE, null, null);
    fund.setLeverageFactor(1.0f);
    fund.setIsin(CashChFundTest.ISIN);
    fund.setIdConnectorIntra(CashChFund.ID);
    fund.setIdConnectorHistory(CashChFund.ID);
    fund.setUrlIntraExtend(CashChFundTest.KEY);
    fund.setUrlHistoryExtend(CashChFundTest.KEY);
    fund.setSLast(100d);
    fund.setSTimestamp(LocalDateTime.now().minusDays(2));
    em.persist(fund);
    return fund.getId();
  }

  @Test
  void concurrentRequestsClaimOnceAndKeepTheNavOnFailure() throws Exception {
    var tx = new TransactionTemplate(transactionManager);
    Integer id = tx.execute(_ -> createFund());
    LocalDate day = LocalDate.now().minusDays(1);
    try (var server = new FixtureHttpServer(); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var connector = CashChFundTest.connector(server);
      var intraday = new IntradayThruConnector<>(repository, parameters, List.of(connector), intradayAccess, null);
      server.status(CashChFundTest.PATH, 200, CashChFundTest.QUOTE.replace("2025-02-03", day.toString()));
      var barrier = new CyclicBarrier(2);
      var tasks = List.of(1, 2).stream().map(_ -> executor.submit(() -> {
        Security stale = repository.findById(id).orElseThrow();
        barrier.await(10, TimeUnit.SECONDS);
        return intraday.updateLastPriceSecurityCurrency(stale, (short) 4, 60);
      })).toList();
      for (var task : tasks) {
        task.get(20, TimeUnit.SECONDS);
      }
      Security fresh = repository.findById(id).orElseThrow();
      assertEquals(123.45, fresh.getSLast());
      assertEquals(day.atStartOfDay(), fresh.getSTimestamp());
      var json = mapper.readTree(mapper.writeValueAsString(fresh));
      assertTrue(json.path("sTimestamp").asString("").startsWith(day.toString()));
      assertFalse(json.has("intradayUpdateTime"));
      assertFalse(json.has("sQuoteTime"));
      assertTrue(fresh.getIntradayUpdateTime().isAfter(LocalDateTime.now().minusMinutes(1)));
      intraday.updateLastPriceSecurityCurrency(fresh, (short) 4, 60);
      assertEquals(1, server.requests().size());

      tx.executeWithoutResult(
          _ -> em.find(Security.class, id).setIntradayTimes(LocalDateTime.now().minusHours(2), day.atStartOfDay()));
      server.status(CashChFundTest.PATH, 200, CashChFundTest.QUOTE.replace("123.45", "null"));
      intraday.updateLastPriceSecurityCurrency(repository.findById(id).orElseThrow(), (short) 4, 60);
      Security failed = repository.findById(id).orElseThrow();
      assertEquals(2, server.requests().size());
      assertEquals(123.45, failed.getSLast());
      assertEquals(day.atStartOfDay(), failed.getSTimestamp());
      assertEquals((short) 1, failed.getRetryIntraLoad());

      var history = new HistoryquoteThruConnector<>(em, parameters, List.of(connector), historyAccess, Security.class,
          null);
      server.status(CashChFundTest.PATH, 200, CashChFundTest.HISTORY.replace("123.45", "null"));
      Security invalid = history.createHistoryQuotesAndSave(repository, failed, day, day);
      assertEquals((short) 1, invalid.getRetryHistoryLoad());
      server.status(CashChFundTest.PATH, 200, CashChFundTest.HISTORY.replaceFirst("\\[.*\\]", "[]"));
      Security empty = history.createHistoryQuotesAndSave(repository, invalid, day, day);
      assertEquals((short) 0, empty.getRetryHistoryLoad());
      assertEquals(4, server.requests().size());
    } finally {
      tx.executeWithoutResult(_ -> em.remove(em.find(Security.class, id)));
    }
  }
}
