package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.annotation.Annotation;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import org.apache.commons.lang3.SerializationUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertySelectiveUpdatableOrWhenNull;
import grafiosch.entities.Role;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.TradingCalendarRuleSet;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.TaskTypeExtended;
import jakarta.persistence.EntityManager;

/**
 * The task that rebuilds the trading calendars takes the id of a rule set or of a stock exchange. A waiting task for
 * one of them must not suppress the task for the other one with the same id. Everything is rolled back.
 */
@GTIntegrationTestContext
@Transactional
@TestPropertySource(properties = { "g.background.worker.enabled=false", "gt.startup.price.update.task=false" })
class CalendarRebuildTaskQueueTest {

  private static final TaskTypeExtended TASK = TaskTypeExtended.CREATE_STOCK_EXCHANGE_CALENDAR_BY_RULE_SET;
  private static final Set<Class<? extends Annotation>> UPDATE_LEVELS = Set
      .of(PropertySelectiveUpdatableOrWhenNull.class, PropertyAlwaysUpdatable.class);
  private static final String RULE_SET = TradingCalendarRuleSet.class.getSimpleName();
  private static final String EXCHANGE = Stockexchange.class.getSimpleName();

  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private EntityManager em;
  @Autowired
  private TradingCalendarRuleSetJpaRepository ruleSets;
  @Autowired
  private StockexchangeJpaRepository stockexchanges;
  @Autowired
  private TaskDataChangeJpaRepository tasks;

  @BeforeEach
  void emptyQueue() {
    jdbc.update("DELETE FROM task_data_change WHERE id_task = ? AND progress_state = 0", TASK.getValue());
    User admin = new User();
    admin.setRoles(List.of(new Role(Role.ROLE_ADMIN)));
    var authentication = new UsernamePasswordAuthenticationToken("admin", "unused");
    authentication.setDetails(admin);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  @AfterEach
  void logout() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("A waiting task of a stock exchange does not suppress the one of a rule set, a second change does not add one")
  void changedRuleSet() throws Exception {
    Integer id = ruleSets.findByMic("XSWX").orElseThrow().getId();
    enqueue(id, EXCHANGE);

    changeRules(id, 2031);
    assertThat(waiting(id)).containsExactlyInAnyOrder(EXCHANGE, RULE_SET);

    changeRules(id, 2032);
    assertThat(waiting(id)).containsExactlyInAnyOrder(EXCHANGE, RULE_SET);
  }

  @Test
  @DisplayName("A waiting task of a rule set does not suppress the one of a stock exchange")
  void changedStockexchange() throws Exception {
    Integer idRuleSet = ruleSets.findByMic("XSWX").orElseThrow().getId();
    Stockexchange stored = stockexchanges.findAll().stream().filter(s -> !s.isNoMarketValue()).findFirst()
        .orElseThrow();
    em.detach(stored);
    stored.setIdTradingCalendarRuleSet(null);
    stored.setIdIndexUpdCalendar(null);
    enqueue(stored.getId(), RULE_SET);
    Stockexchange changed = SerializationUtils.clone(stored);
    changed.setIdTradingCalendarRuleSet(idRuleSet);

    stockexchanges.saveOnlyAttributes(changed, stored, UPDATE_LEVELS);

    assertThat(waiting(stored.getId())).containsExactlyInAnyOrder(EXCHANGE, RULE_SET);
  }

  private void changeRules(Integer id, int authoritativeThrough) throws Exception {
    TradingCalendarRuleSet stored = ruleSets.findById(id).orElseThrow();
    TradingCalendarRuleSet changed = SerializationUtils.clone(stored);
    changed.setRuleYaml("authoritativeThrough: %d\nadditionalClosures: [2001-09-11]".formatted(authoritativeThrough));
    ruleSets.saveOnlyAttributes(changed, stored, UPDATE_LEVELS);
  }

  private void enqueue(Integer id, String entity) {
    tasks.save(new TaskDataChange(TASK, TaskDataExecPriority.PRIO_LOW, LocalDateTime.now(), id, entity));
  }

  private List<String> waiting(Integer id) {
    em.flush();
    return tasks.findByIdTaskIn(List.of(TASK.getValue())).stream()
        .filter(t -> t.getProgressStateType() == ProgressStateType.PROG_WAITING && id.equals(t.getIdEntity()))
        .map(TaskDataChange::getEntity).toList();
  }
}
