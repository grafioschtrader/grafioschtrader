package grafioschtrader.task.exec;

import java.time.Duration;

import org.springframework.stereotype.Component;

import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafioschtrader.config.TaskQueueConfig;
import grafioschtrader.defect.DefectResearchService;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Researches why a security has no prices any more. The entity is the security, and the old value number the
 * administrator who has started the research and whose home tenant pays it. The task is created from the instrument
 * defects only; one created by hand has no administrator and ends before it searches.
 */
@Component
public class SecurityDefectResearchTask implements ITask {

  private static final long TIMEOUT_SECONDS = 1200;

  private final DefectResearchService researchService;

  public SecurityDefectResearchTask(DefectResearchService researchService) {
    this.researchService = researchService;
  }

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.SECURITY_DEFECT_RESEARCH;
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    Double idUser = taskDataChange.getOldValueNumber();
    researchService.run(taskDataChange.getIdEntity(), idUser == null ? null : idUser.intValue(),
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
