package grafioschtrader.task.exec;

import java.time.Duration;

import org.springframework.stereotype.Component;

import grafiosch.entities.TaskDataChange;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafioschtrader.config.TaskQueueConfig;
import grafioschtrader.defect.ConnectorProposalService;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Searches working connectors for the currency pairs and public securities with a defective connector. An administrator
 * starts it from the instrument defects or creates it in the task monitor. It needs several seconds per instrument and
 * mostly waits for the data providers, so it has a queue of its own.
 */
@Component
public class DefectConnectorSearchTask implements ITask {

  private static final long TIMEOUT_SECONDS = 7200;

  private final ConnectorProposalService proposalService;

  public DefectConnectorSearchTask(ConnectorProposalService proposalService) {
    this.proposalService = proposalService;
  }

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.DEFECT_CONNECTOR_SEARCH;
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) {
    proposalService.search(Duration.ofSeconds(TIMEOUT_SECONDS));
  }

  @Override
  public boolean removeAllOtherPendingJobsOfSameTask() {
    return true;
  }

  @Override
  public String getQueue() {
    return TaskQueueConfig.SEARCH_QUEUE;
  }

  @Override
  public boolean canBeInterrupted() {
    return true;
  }

  @Override
  public long getTimeoutInSeconds() {
    return TIMEOUT_SECONDS;
  }
}
