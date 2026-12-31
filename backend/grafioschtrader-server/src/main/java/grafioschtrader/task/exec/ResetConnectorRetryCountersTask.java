package grafioschtrader.task.exec;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafioschtrader.connector.ConnectorHelper;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.generic.GenericFeedConnectorFactory;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Background task that resets retry counters (retry_history_load and retry_intra_load) for connector(s) on active
 * instruments. This task is used to recover from situations where connectors have exceeded their retry limits due to
 * temporary issues like network outages.
 *
 * <p>
 * The task can reset counters for:
 * </p>
 * <ul>
 * <li><strong>Single connector:</strong> When idEntity is set to the idNumber (shortId.hashCode()) of a programmed or
 * an activated generic connector. The task fails without a reset when there is no such connector.</li>
 * <li><strong>All connectors:</strong> When idEntity is null</li>
 * </ul>
 *
 * <p>
 * The earliestStartTime field is used as the reference date to determine which securities are considered active
 * (activeToDate >= earliestStartTime). Currency pairs are always considered active and are reset regardless of date.
 * </p>
 *
 * @see IFeedConnector#getIdNumber()
 * @see ConnectorHelper#getConnectorByIdNumber(List, int)
 */
@Component
public class ResetConnectorRetryCountersTask implements ITask {

  private final SecurityJpaRepository securityJpaRepository;
  private final CurrencypairJpaRepository currencypairJpaRepository;
  private final Supplier<List<IFeedConnector>> feedConnectors;

  /**
   * @param programmedConnectors        the connectors injected by Spring
   * @param genericFeedConnectorFactory source of the generic connectors; lazy, because the factory reaches the
   *                                    instrument services
   */
  public ResetConnectorRetryCountersTask(SecurityJpaRepository securityJpaRepository,
      CurrencypairJpaRepository currencypairJpaRepository, List<IFeedConnector> programmedConnectors,
      @Lazy GenericFeedConnectorFactory genericFeedConnectorFactory) {
    this.securityJpaRepository = securityJpaRepository;
    this.currencypairJpaRepository = currencypairJpaRepository;
    this.feedConnectors = GenericFeedConnectorFactory.withRegisteredConnectors(programmedConnectors,
        genericFeedConnectorFactory);
  }

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.RESET_CONNECTOR_RETRY_COUNTERS;
  }

  @Override
  public List<String> getAllowedEntities() {
    // Empty string allows null/no entity (all connectors)
    // "IFeedConnector" allows specifying a connector by idNumber
    return Arrays.asList("", IFeedConnector.class.getSimpleName());
  }

  @Override
  @Transactional
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    // Get connector ID from idEntity (hashCode -> full ID string)
    Integer connectorIdNumber = taskDataChange.getIdEntity();
    String connectorId = null;
    if (connectorIdNumber != null) {
      IFeedConnector connector = ConnectorHelper.getConnectorByIdNumber(feedConnectors.get(), connectorIdNumber);
      if (connector == null) {
        // Without a connector id the queries below would reset the counters of all connectors
        throw new TaskBackgroundException("gt.reset.retry.connector.unknown", false);
      }
      connectorId = connector.getID(); // e.g., "gt.datafeed.yahoo"
    }

    // Convert earliestStartTime to LocalDate for active check
    LocalDate checkDate = taskDataChange.getEarliestStartTime().toLocalDate();

    // Reset counters (only retry_history_load and retry_intra_load)
    // Currency pairs first (no date filter - always active)
    currencypairJpaRepository.resetRetryCountersByConnector(connectorId);
    // Securities with date filter (activeToDate >= checkDate)
    securityJpaRepository.resetRetryCountersByConnector(connectorId, checkDate);
  }

}
