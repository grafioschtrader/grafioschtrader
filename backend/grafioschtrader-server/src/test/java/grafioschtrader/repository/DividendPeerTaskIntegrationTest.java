package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.apache.commons.lang3.SerializationUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.GlobalParamKeyBaseDefault;
import grafiosch.entities.Globalparameters;
import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafioschtrader.entities.Security;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.TaskTypeExtended;
import jakarta.persistence.EntityManager;

/** When the dividends of one security are requested from the GTNet peers, in a rollback-only transaction. */
@GTIntegrationTestContext
@Transactional
class DividendPeerTaskIntegrationTest {
  private static final byte FROM_PEER = TaskTypeExtended.SECURITY_DIVIDEND_PEER_LOAD.getValue();
  private static final byte FROM_CONNECTOR = TaskTypeExtended.SECURITY_DIVIDEND_UPDATE_FOR_SECURITY.getValue();

  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private TaskDataChangeJpaRepository tasks;
  @Autowired
  private GlobalparametersJpaRepository globalparameters;
  @Autowired
  private EntityManager em;
  @Autowired
  private JdbcTemplate jdbc;

  private Integer id;

  @BeforeEach
  void securityWithConnector() {
    User admin = new User(1);
    admin.setIdUser(1);
    admin.setLocaleStr("en");
    admin.setRoles(List.of(new Role(Role.ROLE_ADMIN)));
    var authentication = new UsernamePasswordAuthenticationToken("dividend peer", "",
        List.of(new SimpleGrantedAuthority(Role.ROLE_ADMIN)));
    authentication.setDetails(admin);
    SecurityContextHolder.getContext().setAuthentication(authentication);
    id = jdbc.queryForObject("SELECT id_securitycurrency FROM security WHERE isin = 'US5801351017' LIMIT 1",
        Integer.class);
    jdbc.update("DELETE FROM task_data_change WHERE id_entity = ?", id);
    jdbc.update("""
        UPDATE security SET id_connector_dividend = 'gt.datafeed.yahoo', url_dividend_extend = 'MCD',
          dist_frequency = 4, active_to_date = '2099-12-31' WHERE id_securitycurrency = ?""", id);
  }

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("A removed dividend connector queues the question to the peers instead of a load that cannot succeed")
  void removedConnector() throws Exception {
    operational(1);
    save(null);
    assertThat(waiting(FROM_PEER)).isEqualTo(1);
    assertThat(waiting(FROM_CONNECTOR)).isZero();
  }

  @Test
  @DisplayName("Without GTNet a removed connector queues nothing, and a set one the load of the connector only")
  void withoutGTNet() throws Exception {
    operational(0);
    save(null);
    assertThat(waiting(FROM_PEER)).isZero();
    assertThat(waiting(FROM_CONNECTOR)).isZero();
    save("gt.datafeed.yahoo");
    assertThat(waiting(FROM_PEER)).isZero();
    assertThat(waiting(FROM_CONNECTOR)).isEqualTo(1);
  }

  @Test
  @DisplayName("Changed splits queue the adjustment once, and the reload only with a connector")
  void changedSplits() {
    Security security = securities.findById(id).orElseThrow();
    security.setIdConnectorDividend(null);
    DividendSplitsHelper.queueDividendReload(security, List.of(), tasks);
    DividendSplitsHelper.queueDividendReload(security, List.of(), tasks);
    assertThat(waiting(FROM_PEER)).isEqualTo(1);
    assertThat(waiting(FROM_CONNECTOR)).isZero();
    security.setIdConnectorDividend("gt.datafeed.yahoo");
    DividendSplitsHelper.queueDividendReload(security, List.of(), tasks);
    assertThat(waiting(FROM_PEER)).isEqualTo(1);
    assertThat(waiting(FROM_CONNECTOR)).isEqualTo(1);
  }

  private void operational(int use) {
    Globalparameters gtNetUse = globalparameters.findById(GlobalParamKeyBaseDefault.GLOB_KEY_GTNET_USE).orElseThrow();
    gtNetUse.setPropertyInt(use);
    globalparameters.saveAndFlush(gtNetUse);
    Globalparameters entry = globalparameters.findById(GlobalParamKeyBaseDefault.GLOB_KEY_GTNET_MY_ENTRY_ID)
        .orElseGet(() -> new Globalparameters(GlobalParamKeyBaseDefault.GLOB_KEY_GTNET_MY_ENTRY_ID));
    entry.setPropertyInt(1);
    entry.setChangedBySystem(true);
    globalparameters.saveAndFlush(entry);
  }

  private void save(String idConnectorDividend) throws Exception {
    Security existing = securities.findById(id).orElseThrow();
    Security sent = SerializationUtils.clone(existing);
    sent.setIdConnectorDividend(idConnectorDividend);
    sent.setUrlDividendExtend(idConnectorDividend == null ? null : "MCD");
    securities.saveOnlyAttributes(sent, existing, securities.getUpdatePropertyLevels(existing));
  }

  private int waiting(byte idTask) {
    em.flush();
    return jdbc.queryForObject("""
        SELECT COUNT(*) FROM task_data_change WHERE id_entity = ? AND id_task = ? AND progress_state = 0""",
        Integer.class, id, idTask);
  }
}
