package grafioschtrader.task.exec;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.BaseConstants;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.gtnet.handler.impl.SecurityLookupHandler;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.gtnet.model.SplitGtnetDTO;
import grafioschtrader.gtnet.model.msg.SecurityLookupMsg;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.task.exec.GTNetSecurityImportTask.PeerSplits;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.TaskTypeExtended;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** Which splits an instance tells about its security, and what the import makes of those it receives. */
@GTIntegrationTestContext
@Transactional
class GTNetSecurityImportSplitIntegrationTest {

  private static final String ISIN = "CH0012032048";
  private static final String CURRENCY = "NOK";
  private static final LocalDate SPLIT_DATE = LocalDate.of(2020, 8, 31);
  private static final SplitGtnetDTO SPLIT = new SplitGtnetDTO(SPLIT_DATE, 1, 4);

  @Autowired
  private GTNetSecurityImportTask importTask;
  @Autowired
  private SecurityLookupHandler lookupHandler;
  @Autowired
  private SecuritysplitJpaRepository splits;
  @Autowired
  private JdbcTemplate jdbc;
  @PersistenceContext
  private EntityManager em;

  private Security security;

  @BeforeEach
  void newSecurity() {
    var dto = new SecurityGtnetLookupDTO();
    dto.setIsin(ISIN);
    dto.setName("Split test");
    dto.setCurrency(CURRENCY);
    dto.setActiveFromDate(LocalDate.of(2010, 1, 4));
    dto.setMatchedSplitConnector("gt.datafeed.yahoo");
    dto.setMatchedDividendConnector("gt.datafeed.yahoo");
    dto.setMatchedAssetClassId(jdbc.queryForObject(
        "SELECT MIN(id_asset_class) FROM assetclass WHERE category_type = 0 AND spec_invest_instrument = 0",
        Integer.class));
    security = importTask.createSecurityFromDTO(dto);
    em.flush();
  }

  @Test
  @DisplayName("Splits that fit the prices are stored without a split job, and the dividends are loaded once")
  void fittingSplits() {
    prices(120, 122, 124, 119);
    importTask.loadSplitsAndDividends(security, new PeerSplits(List.of(SPLIT), true));
    assertThat(stored()).containsExactly(SPLIT);
    assertThat(splits.findByIdSecuritycurrencyOrderBySplitDateAsc(security.getIdSecuritycurrency()))
        .extracting(Securitysplit::getCreateType).containsExactly(CreateType.CONNECTOR_CREATED);
    assertJobs(0, 1);
  }

  @Test
  @DisplayName("A split whose jump is still in the prices is left out and the split connector is asked")
  void splitAgainstThePrices() {
    prices(480, 488, 124, 119);
    var older = new SplitGtnetDTO(LocalDate.of(2014, 6, 9), 1, 7);
    importTask.loadSplitsAndDividends(security, new PeerSplits(List.of(older, SPLIT), true));
    assertThat(stored()).containsExactly(older);
    assertThat(jobs(TaskTypeExtended.SECURITY_SPLIT_UPDATE_FOR_SECURITY)).isEqualTo(1);
  }

  @Test
  @DisplayName("No split job when the peer confirms that there was no split, one when it cannot tell")
  void noSplits() {
    importTask.loadSplitsAndDividends(security, new PeerSplits(List.of(), true));
    assertJobs(0, 1);
    importTask.loadSplitsAndDividends(security, new PeerSplits(List.of(), false));
    assertThat(jobs(TaskTypeExtended.SECURITY_SPLIT_UPDATE_FOR_SECURITY)).isEqualTo(1);
  }

  @Test
  @DisplayName("A split of the last days is stored, but the split job still checks whether the prices follow")
  void recentSplit() {
    var recent = new SplitGtnetDTO(LocalDate.now().minusDays(1), 1, 4);
    importTask.loadSplitsAndDividends(security, new PeerSplits(List.of(recent), true));
    assertThat(stored()).containsExactly(recent);
    assertThat(jobs(TaskTypeExtended.SECURITY_SPLIT_UPDATE_FOR_SECURITY)).isEqualTo(1);
  }

  @Test
  @DisplayName("Values outside the permitted ranges are not stored and do not stop the import")
  void invalidSplits() {
    importTask.loadSplitsAndDividends(security, new PeerSplits(List.of(new SplitGtnetDTO(null, 1, 2),
        new SplitGtnetDTO(SPLIT_DATE, 0, 4), new SplitGtnetDTO(LocalDate.now().plusDays(9), 1, 2)), true));
    em.flush();
    assertThat(stored()).isEmpty();
    assertThat(jobs(TaskTypeExtended.SECURITY_SPLIT_UPDATE_FOR_SECURITY)).isEqualTo(1);
  }

  @Test
  @DisplayName("Another peer's splits are taken when the best match cannot tell them, but only of the same security")
  void splitsOfAnotherPeer() {
    SecurityGtnetLookupDTO best = answer(ISIN, null, 0);
    SecurityGtnetLookupDTO otherSecurity = answer("CH0038863350", List.of(new SplitGtnetDTO(SPLIT_DATE, 1, 2)), 0);
    SecurityGtnetLookupDTO failing = answer(ISIN, List.of(), 3);
    SecurityGtnetLookupDTO reliable = answer(ISIN, List.of(SPLIT), 0);
    assertThat(GTNetSecurityImportTask.splitsOf(List.of(otherSecurity, failing, best, reliable), best))
        .isEqualTo(new PeerSplits(List.of(SPLIT), true));
    assertThat(GTNetSecurityImportTask.splitsOf(List.of(otherSecurity, best), best))
        .isEqualTo(new PeerSplits(List.of(), false));
  }

  @Test
  @DisplayName("The supplier leaves out the split of a recorded spin-off and names no list when it cannot tell")
  void supplier() {
    assertThat(lookup().getSplits()).isEmpty();

    security.setRetrySplitLoad((short) 1);
    em.flush();
    assertThat(lookup().getSplits()).isNull();

    store(SPLIT);
    store(new SplitGtnetDTO(LocalDate.of(2023, 1, 4), 1000, 1281));
    var spinOff = new SecurityAction();
    spinOff.setActionType(SecurityActionType.SPIN_OFF);
    spinOff.setSecurityOld(security);
    spinOff.setIsinOld(ISIN);
    spinOff.setActionDate(LocalDate.of(2023, 1, 4));
    spinOff.setCreatedBy(BaseConstants.SYSTEM_ID_USER);
    spinOff.setCreationTime(LocalDateTime.now());
    em.persist(spinOff);
    em.flush();
    assertThat(lookup().getSplits()).containsExactly(SPLIT);
    assertThat(lookup().getSplitCount()).isEqualTo(1);
  }

  private SecurityGtnetLookupDTO lookup() {
    List<SecurityGtnetLookupDTO> answer = ReflectionTestUtils.invokeMethod(lookupHandler, "findLocalSecurities",
        new SecurityLookupMsg(ISIN, CURRENCY, null), null);
    assertThat(answer).hasSize(1);
    return answer.getFirst();
  }

  private static SecurityGtnetLookupDTO answer(String isin, List<SplitGtnetDTO> splits, int retry) {
    var dto = new SecurityGtnetLookupDTO();
    dto.setIsin(isin);
    dto.setCurrency(CURRENCY);
    dto.setSplits(splits);
    dto.setRetrySplitLoad((short) retry);
    return dto;
  }

  private void store(SplitGtnetDTO split) {
    Securitysplit stored = split.toSecuritysplit(security.getIdSecuritycurrency());
    stored.setCreateModifyTime(LocalDateTime.now());
    em.persist(stored);
  }

  /** Two closes before the split date and the others from it on. */
  private void prices(double... closes) {
    for (int i = 0; i < closes.length; i++) {
      var quote = new Historyquote(security.getIdSecuritycurrency(), HistoryquoteCreateType.CONNECTOR_CREATED,
          SPLIT_DATE.plusDays(i - 2), closes[i]);
      em.persist(quote);
    }
    em.flush();
  }

  private List<SplitGtnetDTO> stored() {
    return splits.findByIdSecuritycurrencyOrderBySplitDateAsc(security.getIdSecuritycurrency()).stream()
        .map(SplitGtnetDTO::of).toList();
  }

  private void assertJobs(int splitJobs, int dividendJobs) {
    assertThat(jobs(TaskTypeExtended.SECURITY_SPLIT_UPDATE_FOR_SECURITY)).isEqualTo(splitJobs);
    assertThat(jobs(TaskTypeExtended.SECURITY_DIVIDEND_UPDATE_FOR_SECURITY)).isEqualTo(dividendJobs);
  }

  private int jobs(TaskTypeExtended type) {
    em.flush();
    return jdbc.queryForObject("SELECT COUNT(*) FROM task_data_change WHERE id_task = ? AND id_entity = ?",
        Integer.class, type.getValue(), security.getIdSecuritycurrency());
  }
}
