package grafioschtrader.task.exec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.BaseConstants;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.service.EntityLimitService;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.GTNetSecurityImpHead;
import grafioschtrader.entities.GTNetSecurityImpPos;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.repository.DividendSplitsHelper;
import grafioschtrader.repository.GTNetSecurityImpPosJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.CreateType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** Whom a security of the GTNet import belongs to and which one can be deleted through its position. */
@GTIntegrationTestContext
@Transactional
class GTNetSecurityImportOwnerIntegrationTest {

  private static final String ISIN = "CH0012032048";
  private static final String CURRENCY = "NOK";

  @Autowired
  private GTNetSecurityImportTask importTask;
  @Autowired
  private GTNetSecurityImpPosJpaRepository positions;
  @Autowired
  private EntityLimitService entityLimitService;
  @Autowired
  private TaskDataChangeJpaRepository tasks;
  @Autowired
  private JdbcTemplate jdbc;
  @PersistenceContext
  private EntityManager em;
  @Value("${g.main.user.admin.mail}")
  private String mainAdminMail;

  private Integer idTenant;
  private GTNetSecurityImpHead head;

  @BeforeEach
  void importSet() {
    idTenant = jdbc.queryForObject("SELECT MIN(id_tenant) FROM tenant", Integer.class);
    head = new GTNetSecurityImpHead(idTenant, "Owner test", null);
    em.persist(head);
  }

  @Test
  @DisplayName("The main administrator owns an imported security, the system user only without an administrator")
  void owner() {
    jdbc.update("UPDATE user SET email = 'nobody@test.local' WHERE email = ?", mainAdminMail);
    assertThat(storedCreator(createSecurity(ISIN))).isEqualTo(BaseConstants.SYSTEM_ID_USER);

    Integer idAdmin = jdbc.queryForObject("SELECT MIN(id_user) FROM user WHERE id_user <> ?", Integer.class,
        BaseConstants.SYSTEM_ID_USER);
    jdbc.update("UPDATE user SET email = ? WHERE id_user = ?", mainAdminMail, idAdmin);
    assertThat(storedCreator(createSecurity("CH0038863350"))).isEqualTo(idAdmin);
  }

  @Test
  @DisplayName("An imported security counts for the tenant of the import set and not for its owner")
  void limitOfTheImportingTenant() {
    User importing = user(idTenant);
    User other = user(idTenant + 100000);
    int before = entityLimitService.count(importing, LimitKeyConfig.KEY_GTNET_SECURITY_IMPORT, null);
    position(createSecurity(ISIN), true);
    assertThat(entityLimitService.count(importing, LimitKeyConfig.KEY_GTNET_SECURITY_IMPORT, null))
        .isEqualTo(before + 1);
    assertThat(entityLimitService.count(other, LimitKeyConfig.KEY_GTNET_SECURITY_IMPORT, null)).isZero();
  }

  @Test
  @DisplayName("A created security is deleted with its splits, dividends and waiting jobs")
  void deleteCreatedSecurity() {
    Security security = createSecurity(ISIN);
    Integer id = security.getIdSecuritycurrency();
    var split = new Securitysplit(id, LocalDate.of(2024, 5, 6), 1, 2, CreateType.CONNECTOR_CREATED);
    split.setCreateModifyTime(LocalDateTime.now());
    em.persist(split);
    var dividend = new Dividend(id, LocalDate.of(2024, 5, 6), LocalDate.of(2024, 5, 8), 1d, 1d, CURRENCY,
        CreateType.CONNECTOR_CREATED);
    dividend.setCreateModifyTime(LocalDateTime.now());
    em.persist(dividend);
    var ofPeer = new Dividend(id, LocalDate.of(2023, 5, 8), null, 1d, 1d, CURRENCY, CreateType.PEER_CREATED);
    ofPeer.setCreateModifyTime(LocalDateTime.now());
    em.persist(ofPeer);
    security.setIdConnectorSplit("gt.datafeed.yahoo");
    DividendSplitsHelper.queueFirstLoad(security, true, tasks);
    GTNetSecurityImpPos position = position(security, true);

    GTNetSecurityImpPos updated = positions.deleteLinkedSecurity(position.getIdGtNetSecurityImpPos(), idTenant);
    em.flush();

    assertThat(updated.getSecurity()).isNull();
    assertThat(updated.isSecurityCreatedByImport()).isFalse();
    assertThat(count("security WHERE id_securitycurrency = ?", id)).isZero();
    assertThat(count("task_data_change WHERE entity = 'Security' AND id_entity = ?", id)).isZero();
  }

  @Test
  @DisplayName("A security that was only linked stays, also when the client claims that the import created it")
  void linkedSecurityStays() {
    Security security = createSecurity(ISIN);
    GTNetSecurityImpPos stored = position(security, false);

    var forged = new GTNetSecurityImpPos(head.getId(), null, "OWNTST", CURRENCY);
    forged.setIdGtNetSecurityImpPos(stored.getIdGtNetSecurityImpPos());
    forged.setSecurityCreatedByImport(true);
    GTNetSecurityImpPos saved = positions.saveWithTenantCheck(forged, idTenant);
    em.flush();

    assertThat(saved.isSecurityCreatedByImport()).isFalse();
    assertThat(saved.getSecurity()).isEqualTo(security);
    assertThatThrownBy(() -> positions.deleteLinkedSecurity(saved.getIdGtNetSecurityImpPos(), idTenant))
        .isInstanceOf(DataViolationException.class);
    assertThat(count("security WHERE id_securitycurrency = ?", security.getIdSecuritycurrency())).isEqualTo(1);
  }

  private Security createSecurity(String isin) {
    var dto = new SecurityGtnetLookupDTO();
    dto.setIsin(isin);
    dto.setName("Owner test " + isin);
    dto.setTickerSymbol("OWNTST");
    dto.setCurrency(CURRENCY);
    dto.setActiveFromDate(LocalDate.of(2020, 1, 2));
    dto.setMatchedAssetClassId(jdbc.queryForObject(
        "SELECT MIN(id_asset_class) FROM assetclass WHERE category_type = 0 AND spec_invest_instrument = 0",
        Integer.class));
    Security security = importTask.createSecurityFromDTO(dto);
    em.flush();
    return security;
  }

  private GTNetSecurityImpPos position(Security security, boolean createdByImport) {
    var position = new GTNetSecurityImpPos(head.getId(), security.getIsin(), null, CURRENCY);
    position.setSecurity(security);
    position.setSecurityCreatedByImport(createdByImport);
    em.persist(position);
    em.flush();
    return position;
  }

  private static User user(Integer idTenant) {
    User user = new User(1);
    user.setIdTenant(idTenant);
    return user;
  }

  private Integer storedCreator(Security security) {
    return jdbc.queryForObject("SELECT created_by FROM securitycurrency WHERE id_securitycurrency = ?", Integer.class,
        security.getIdSecuritycurrency());
  }

  private int count(String fromWhere, Integer id) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM " + fromWhere, Integer.class, id);
  }
}
