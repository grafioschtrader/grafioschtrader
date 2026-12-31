package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import org.apache.commons.validator.routines.checkdigit.ISINCheckDigit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.Globalparameters;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.connector.calendar.IDividendCalendarFeedConnector;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.DistributionFrequency;
import grafioschtrader.types.SpecialInvestmentInstruments;
import jakarta.persistence.EntityManager;

/**
 * A dividend of the calendar whose connector does not know it, on the migrated test schema in a rollback-only
 * transaction. Only the connector and the calendar are replaced, because both would ask a provider.
 */
@GTIntegrationTestContext
@Transactional
class DividendCalendarIntegrationTest {
  private static final String ISIN = isin("CH998765470");
  private static final LocalDate EX_DATE = LocalDate.of(2026, 6, 10);
  private static final LocalDate STORED_EX_DATE = LocalDate.of(2026, 3, 10);

  @Autowired
  private EntityManager em;
  @Autowired
  private AutowireCapableBeanFactory beanFactory;
  @Autowired
  private DividendJpaRepository dividends;
  @Autowired
  private GlobalparametersJpaRepository globalparameters;
  @Autowired
  private GlobalparametersService globalparametersService;

  private final DeliveringConnector connector = new DeliveringConnector();
  private DividendJpaRepositoryImpl repository;
  private Security security;

  @BeforeEach
  void fixtures() {
    repository = beanFactory.createBean(DividendJpaRepositoryImpl.class);
    ReflectionTestUtils.setField(repository, "feedConnectors", new ArrayList<>(List.of(connector)));
    ReflectionTestUtils.setField(repository, "dividendCalendarFeedConnectors",
        new ArrayList<>(List.of(new OneDividendCalendar())));
    security = equity();
    readOneCalendarDay();
  }

  @Test
  @DisplayName("A connector that delivers nothing loses neither the dividend of the calendar nor the stored ones")
  void emptyAnswer() {
    store(STORED_EX_DATE, 2.0);
    Securitysplit split = new Securitysplit(security.getId(), EX_DATE.plusDays(20), 1, 2, CreateType.CONNECTOR_CREATED);
    split.setCreateModifyTime(EX_DATE.plusDays(20).atStartOfDay());
    em.persist(split);

    repository.appendThruDividendCalendar();

    List<Dividend> stored = stored();
    assertThat(stored).extracting(Dividend::getExDate).containsExactly(STORED_EX_DATE, EX_DATE);
    assertThat(stored.getLast().getAmount()).isEqualTo(3.0);
    assertThat(stored.getLast().getAmountAdjusted()).as("adjusted to the later split 1:2").isEqualTo(1.5);
    assertThat(stored.getLast().getPayDate()).isEqualTo(EX_DATE.plusDays(5));
  }

  @Test
  @DisplayName("A connector that fails does not lose the dividend of the calendar, which is stored only once")
  void failingConnector() {
    store(STORED_EX_DATE, 2.0);
    connector.failing = true;

    repository.appendThruDividendCalendar();
    readOneCalendarDay();
    repository.appendThruDividendCalendar();

    assertThat(stored()).extracting(Dividend::getExDate).containsExactly(STORED_EX_DATE, EX_DATE);
    assertThat(em.find(Security.class, security.getId()).getRetryDividendLoad()).isEqualTo((short) 2);
  }

  @Test
  @DisplayName("Without any dividend a failed load is repeated daily, a stored one would hide the missing history")
  void failingFirstLoad() {
    connector.failing = true;
    repository.appendThruDividendCalendar();
    assertThat(stored()).isEmpty();

    security.setRetryDividendLoad(globalparametersService.getMaxDividendRetry());
    readOneCalendarDay();
    repository.appendThruDividendCalendar();
    assertThat(stored()).as("no further attempt follows").extracting(Dividend::getExDate).containsExactly(EX_DATE);
  }

  @Test
  @DisplayName("Delivered dividends replace the stored ones and are completed by the calendar")
  void deliveredDividends() {
    store(STORED_EX_DATE, 2.0);
    connector.delivered = List.of(dividend(LocalDate.of(2025, 6, 10), 1.8), dividend(STORED_EX_DATE, 2.1));

    repository.appendThruDividendCalendar();

    assertThat(stored()).extracting(Dividend::getAmount).containsExactly(1.8, 2.1, 3.0);
  }

  @Test
  @DisplayName("Delivered dividends replace those of a peer in their period, earlier ones and the user's stay")
  void deliveredDividendsReplaceThoseOfAPeer() {
    store(LocalDate.of(2015, 6, 10), 1.0, CreateType.PEER_CREATED);
    store(LocalDate.of(2025, 6, 9), 1.8, CreateType.PEER_CREATED);
    store(LocalDate.of(2025, 9, 10), 1.9, CreateType.PEER_CREATED);
    store(STORED_EX_DATE, 2.0, CreateType.PEER_CREATED);
    store(EX_DATE, 7.0, CreateType.ADD_MODIFIED_USER);
    security.setRetryDividendLoad(globalparametersService.getMaxDividendRetry());
    connector.delivered = List.of(dividend(LocalDate.of(2025, 6, 10), 1.8), dividend(STORED_EX_DATE, 2.1),
        dividend(EX_DATE, 3.0));

    repository.loadAllDividendDataFromConnector(security);

    assertThat(stored()).extracting(Dividend::getExDate, Dividend::getAmount, Dividend::getCreateType).containsExactly(
        tuple(LocalDate.of(2015, 6, 10), 1.0, CreateType.PEER_CREATED),
        tuple(LocalDate.of(2025, 6, 10), 1.8, CreateType.CONNECTOR_CREATED),
        tuple(STORED_EX_DATE, 2.1, CreateType.CONNECTOR_CREATED), tuple(EX_DATE, 7.0, CreateType.ADD_MODIFIED_USER));
    assertThat(em.find(Security.class, security.getId()).getRetryDividendLoad()).isZero();
  }

  @Test
  @DisplayName("The periodic update replaces dividends of a peer, also when it delivers as many as a user has entered")
  void periodicUpdateReplacesThoseOfAPeer() {
    LocalDate old = LocalDate.now().minusYears(2);
    store(old, 2.0, CreateType.PEER_CREATED);
    store(old.plusDays(90), 7.0, CreateType.ADD_MODIFIED_USER);
    security.setDividendEarliestNextCheck(old.atStartOfDay());
    connector.delivered = List.of(dividend(old, 2.1));
    // The update would ask the providers of all other securities
    em.flush();
    em.createNativeQuery("UPDATE security SET retry_dividend_load = 1000 WHERE id_securitycurrency <> ?1")
        .setParameter(1, security.getId()).executeUpdate();

    repository.periodicallyUpdate();

    assertThat(stored()).extracting(Dividend::getAmount, Dividend::getCreateType)
        .containsExactly(tuple(2.1, CreateType.CONNECTOR_CREATED), tuple(7.0, CreateType.ADD_MODIFIED_USER));
  }

  @Test
  @DisplayName("Dividends of a peer stay when the connector delivers none or fails; only an answer resets the attempts")
  void withoutDeliveryThoseOfAPeerStay() {
    store(STORED_EX_DATE, 2.0, CreateType.PEER_CREATED);
    security.setRetryDividendLoad((short) 1);
    connector.failing = true;
    repository.loadAllDividendDataFromConnector(security);
    assertThat(em.find(Security.class, security.getId()).getRetryDividendLoad()).isEqualTo((short) 2);

    connector.failing = false;
    repository.loadAllDividendDataFromConnector(em.find(Security.class, security.getId()));

    assertThat(stored()).extracting(Dividend::getCreateType).containsExactly(CreateType.PEER_CREATED);
    assertThat(em.find(Security.class, security.getId()).getRetryDividendLoad()).isZero();
  }

  @Test
  @DisplayName("A dividend of the calendar a peer dates one day later is not stored a second time")
  void calendarAndPeerDifferByADay() {
    store(EX_DATE.plusDays(1), 3.0, CreateType.PEER_CREATED);
    repository.appendThruDividendCalendar();
    assertThat(stored()).extracting(Dividend::getExDate).containsExactly(EX_DATE.plusDays(1));
  }

  /** Lets the next call read the calendar of today only. */
  private void readOneCalendarDay() {
    LocalDate today = LocalDate.now();
    if (em.find(TradingDaysPlus.class, today) == null) {
      em.persist(new TradingDaysPlus(today));
    }
    Globalparameters lastRead = new Globalparameters(GlobalParamKeyDefault.GLOB_KEY_YOUNGEST_DIVIDEND_APPEND_DATE);
    lastRead.setPropertyDate(today.minusDays(1));
    lastRead.setChangedBySystem(true);
    globalparameters.saveAndFlush(lastRead);
  }

  private List<Dividend> stored() {
    em.flush();
    em.clear();
    return dividends.findByIdSecuritycurrencyOrderByExDateAsc(security.getId());
  }

  private void store(LocalDate exDate, double amount) {
    store(exDate, amount, CreateType.CONNECTOR_CREATED);
  }

  private void store(LocalDate exDate, double amount, CreateType createType) {
    Dividend dividend = dividend(exDate, amount);
    dividend.setCreateType(createType);
    dividend.setAmountAdjusted(amount);
    dividend.setCreateModifyTime(exDate.atStartOfDay());
    em.persist(dividend);
  }

  private Dividend dividend(LocalDate exDate, double amount) {
    return new Dividend(security.getId(), exDate, null, amount, null, "CHF", CreateType.CONNECTOR_CREATED);
  }

  private Security equity() {
    Assetclass assetClass = em.createQuery("""
        SELECT a FROM Assetclass a WHERE a.categoryType = ?1 AND a.specialInvestmentInstrument = ?2
        ORDER BY a.idAssetClass""", Assetclass.class).setParameter(1, AssetclassType.EQUITIES.getValue())
        .setParameter(2, SpecialInvestmentInstruments.DIRECT_INVESTMENT.getValue()).setMaxResults(1).getSingleResult();
    Stockexchange exchange = em
        .createQuery("SELECT s FROM Stockexchange s ORDER BY s.idStockexchange", Stockexchange.class).setMaxResults(1)
        .getSingleResult();
    Security equity = new Security("Dividend calendar", "CHF", assetClass, exchange, LocalDate.of(2020, 1, 1),
        LocalDate.of(2099, 12, 31), null, "DIVCAL", ISIN);
    equity.setLeverageFactor(1);
    equity.setCreatedBy(0);
    equity.setDistributionFrequency(DistributionFrequency.DF_QUARTERLY);
    equity.setIdConnectorDividend(connector.getID());
    em.persist(equity);
    em.flush();
    return equity;
  }

  private static String isin(String base) {
    try {
      return base + ISINCheckDigit.ISIN_CHECK_DIGIT.calculate(base);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static class OneDividendCalendar implements IDividendCalendarFeedConnector {
    @Override
    public List<CalendarDividends> getExDateDividend(LocalDate exDate) {
      CalendarDividends dividend = new CalendarDividends("Dividend calendar", EX_DATE, EX_DATE.plusDays(5), 3.0);
      dividend.isin = ISIN;
      dividend.currency = "CHF";
      return List.of(dividend);
    }

    @Override
    public int getPriority() {
      return 1;
    }

    @Override
    public boolean supportISIN() {
      return true;
    }
  }

  /** Delivers amounts as paid. */
  private static class DeliveringConnector extends BaseFeedConnector {
    private List<Dividend> delivered = List.of();
    private boolean failing;

    DeliveringConnector() {
      super(Map.of(FeedSupport.FS_DIVIDEND, new FeedIdentifier[] { FeedIdentifier.DIVIDEND }), "dividendcalendartest",
          "Dividend calendar test", null, EnumSet.noneOf(UrlCheck.class));
    }

    @Override
    public List<Dividend> getDividendHistory(Security security, LocalDate fromDate) throws Exception {
      if (failing) {
        throw new IOException("The provider does not answer");
      }
      return new ArrayList<>(delivered);
    }
  }
}
