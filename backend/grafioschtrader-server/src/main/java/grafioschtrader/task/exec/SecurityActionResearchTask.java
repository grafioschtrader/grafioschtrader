package grafioschtrader.task.exec;

import java.time.Duration;

import org.springframework.stereotype.Component;

import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafioschtrader.config.TaskQueueConfig;
import grafioschtrader.securityaction.research.SecurityActionResearchService;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Researches one case of a missing security action. The entity is the case, and the old value number the administrator
 * who has started the research and whose home tenant pays it. The task is created from the work list only.
 */
@Component
public class SecurityActionResearchTask implements ITask {

  private static final long TIMEOUT_SECONDS = 1200;

  private final SecurityActionResearchService researchService;

  public SecurityActionResearchTask(SecurityActionResearchService researchService) {
    this.researchService = researchService;
  }

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.SECURITY_ACTION_RESEARCH;
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    researchService.run(taskDataChange.getIdEntity(), taskDataChange.getOldValueNumber().intValue(),
        Duration.ofSeconds(TIMEOUT_SECONDS));
  }

  /** Runs in the queue of the language model tasks, beside the main queue. */
  @Override
  public String getQueue() {
    return TaskQueueConfig.AI_QUEUE;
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
