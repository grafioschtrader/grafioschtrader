package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.HoldingsContent;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.FundHoldingJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.repository.SecuritySectorWeightJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.sector.SectorPublicationPolicy.Decision;
import grafioschtrader.task.exec.SecuritySectorLoadTask;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;

/** Separate commits reproduce a stopped worker between classification and the dependent fund calculation. */
@GTIntegrationTestContext
@TestPropertySource(properties = { "gt.use.sector=true", "gt.sector.sources=", "gt.sector.load.cron=-",
    "g.background.worker.enabled=false", "gt.startup.price.update.task=false" })
class SecuritySectorLoadTaskTest {
  private static final LocalDateTime FETCHED = LocalDateTime.of(2026, 1, 12, 8, 30);

  @Autowired
  private PlatformTransactionManager manager;
  @Autowired
  private SecuritySectorLoadTask task;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private SecuritySectorConfigJpaRepository configs;
  @Autowired
  private SecuritySectorProfileJpaRepository profiles;
  @Autowired
  private SecuritySectorWeightJpaRepository weights;
  @Autowired
  private FundHoldingJpaRepository holdings;
  @Autowired
  private SectorConfigService configuration;
  @Autowired
  private SectorProfileStore store;
  @Autowired
  private EquityIssueService resolver;

  private Integer fund;

  @Test
  @DisplayName("The next offline load completes committed sector changes without replacing the imported positions")
  void resumesPendingRecomputation() throws TaskBackgroundException {
    var tx = new TransactionTemplate(manager);
    fund = tx.execute(_ -> publishFile());
    Integer issue = holdings.findByIdSecuritycurrency(fund).getFirst().getIdEquityIssue();
    tx.executeWithoutResult(_ -> resolver.resolveHoldings(SectorSource.ISHARES, List.of(position("Health Care")),
        FETCHED.toLocalDate(), false));
    assertThat(profiles.findById(fund).orElseThrow().isRecomputePending()).isTrue();
    assertThat(weights.findByIdSecuritycurrency(fund)).singleElement()
        .satisfies(row -> assertThat(row.getSector()).isEqualTo(EconomicSector.UNCLASSIFIED));

    task.doWork(new TaskDataChange(task.getTaskType(), TaskDataExecPriority.PRIO_VERY_LOW, LocalDateTime.now(), fund,
        Security.class.getSimpleName()));

    var profile = profiles.findById(fund).orElseThrow();
    assertThat(profile.isRecomputePending()).isFalse();
    assertThat(profile.getFetchedTime()).isEqualTo(FETCHED);
    assertThat(profile.getSource()).isEqualTo(SectorSource.HOLDINGS_FILE);
    assertThat(weights.findByIdSecuritycurrency(fund)).singleElement().satisfies(row -> {
      assertThat(row.getSector()).isEqualTo(EconomicSector.HEALTH_CARE);
      assertThat(row.getWeight()).isEqualTo(1.0);
    });
    assertThat(holdings.findByIdSecuritycurrency(fund)).singleElement().satisfies(row -> {
      assertThat(row.getIdEquityIssue()).isEqualTo(issue);
      assertThat(row.getWeight()).isEqualTo(1.0);
    });
  }

  private Integer publishFile() {
    Security security = securities.findByIsinAndCurrency("US78355W1062", "USD");
    Integer id = security.getIdSecuritycurrency();
    assertThat(profiles.existsById(id)).isFalse();
    assertThat(configs.existsById(id)).isFalse();
    configuration.configure(security, null).setRefreshRequestedTime(null);
    var rows = List.of(new RawPosition(null, "XSWX", "TEST.RECOVERY", "Example", null, "EQUITY", null, 100, null));
    var answer = new CompositionAnswer(SectorOutcome.VALID, new HoldingsContent(rows), WeightUnit.PERCENT,
        WeightBasis.WHOLE_FUND, true, FETCHED.toLocalDate(), null, Replication.UNKNOWN, null, null, null, 0);
    var mappings = resolver.resolveHoldings(SectorSource.HOLDINGS_FILE, rows, answer.asOfDate(), false);
    store.publish(store.forUpdate(id), Decision.REPLACE, SectorSource.HOLDINGS_FILE, answer, FETCHED,
        SectorCalculator.calculate(answer, mappings, null).distribution(), null);
    return id;
  }

  private static RawPosition position(String sector) {
    return new RawPosition(null, "SIX Swiss Exchange", "TEST.RECOVERY", "Example", null, "Equity", sector, 100, null);
  }

  @AfterEach
  void removePublication() {
    if (fund != null) {
      new TransactionTemplate(manager).executeWithoutResult(_ -> {
        profiles.deleteById(fund);
        configs.deleteById(fund);
        resolver.deleteUnreferenced();
      });
    }
  }
}
