package grafioschtrader.task.exec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.dto.TaskDataChangeFormConstraints;
import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.generic.GenericFeedConnectorFactory;
import grafioschtrader.repository.FeedConnectorEntityIdOptionsProvider;
import grafioschtrader.rest.GTIntegrationTestContext;

/** Resetting the retry counters of one connector must never touch the instruments of another one. */
@GTIntegrationTestContext
@Transactional
class ResetConnectorRetryCountersIntegrationTest {

  private static final String OTHER_CONNECTOR = "gt.datafeed.yahoo";

  @Autowired
  private ResetConnectorRetryCountersTask task;
  @Autowired
  private GenericFeedConnectorFactory genericConnectors;
  @Autowired
  private FeedConnectorEntityIdOptionsProvider optionsProvider;
  @Autowired
  private JdbcTemplate jdbc;

  private IFeedConnector generic;
  private Integer idOfGeneric;
  private Integer idOfOther;

  @BeforeEach
  void exhaustedInstruments() {
    generic = genericConnectors.getRegisteredConnectors().getFirst();
    List<Integer> ids = jdbc.queryForList(
        "SELECT id_securitycurrency FROM security WHERE active_to_date > ? ORDER BY id_securitycurrency LIMIT 2",
        Integer.class, LocalDate.now());
    idOfGeneric = ids.getFirst();
    idOfOther = ids.getLast();
    assertThat(idOfGeneric).isNotEqualTo(idOfOther);
    exhaust(idOfGeneric, generic.getID());
    exhaust(idOfOther, OTHER_CONNECTOR);
  }

  @Test
  @DisplayName("A generic connector is offered for selection and only its instruments are reset")
  void genericConnector() throws Exception {
    TaskDataChangeFormConstraints constraints = new TaskDataChangeFormConstraints();
    optionsProvider.addEntityIdOptions(constraints);
    assertThat(constraints.sharedEntityIdOptions.get(IFeedConnector.class.getSimpleName()))
        .anyMatch(option -> option.key.equals(String.valueOf(generic.getIdNumber())));

    task.doWork(taskFor(generic.getIdNumber()));

    assertThat(retries(idOfGeneric)).isEqualTo(List.of(0, 0));
    assertThat(retries(idOfOther)).isEqualTo(List.of(3, 3));
  }

  @Test
  @DisplayName("An unknown connector fails the task and resets nothing")
  void unknownConnector() {
    assertThatThrownBy(() -> task.doWork(taskFor("no-such-connector".hashCode())))
        .isInstanceOf(TaskBackgroundException.class);

    assertThat(retries(idOfGeneric)).isEqualTo(List.of(3, 3));
    assertThat(retries(idOfOther)).isEqualTo(List.of(3, 3));
  }

  @Test
  @DisplayName("Without a connector the instruments of all connectors are reset")
  void allConnectors() throws Exception {
    task.doWork(taskFor(null));

    assertThat(retries(idOfGeneric)).isEqualTo(List.of(0, 0));
    assertThat(retries(idOfOther)).isEqualTo(List.of(0, 0));
  }

  private static TaskDataChange taskFor(Integer idNumber) {
    TaskDataChange taskDataChange = new TaskDataChange();
    taskDataChange.setIdEntity(idNumber);
    taskDataChange.setEarliestStartTime(LocalDate.now().atStartOfDay());
    return taskDataChange;
  }

  private void exhaust(Integer id, String idConnector) {
    jdbc.update("UPDATE securitycurrency SET id_connector_history = ?, id_connector_intra = ?, retry_history_load = 3, "
        + "retry_intra_load = 3 WHERE id_securitycurrency = ?", idConnector, idConnector, id);
  }

  private List<Integer> retries(Integer id) {
    return jdbc.queryForObject(
        "SELECT retry_history_load, retry_intra_load FROM securitycurrency WHERE id_securitycurrency = ?",
        (row, _) -> List.of(row.getInt(1), row.getInt(2)), id);
  }
}
