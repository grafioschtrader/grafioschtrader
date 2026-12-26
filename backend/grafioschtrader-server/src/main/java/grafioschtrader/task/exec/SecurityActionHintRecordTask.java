package grafioschtrader.task.exec;

import org.springframework.stereotype.Component;

import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafioschtrader.service.SecurityActionHintRecordingService;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Records the ISIN change of one case an administrator has ticked in the work list. The entity is the case, the old
 * value number the administrator and the old value string what the administrator has seen of the case. It runs in the
 * main queue, one case after the other and before the price loads the recording of the successors enqueues.
 */
@Component
public class SecurityActionHintRecordTask implements ITask {

  private final SecurityActionHintRecordingService recordingService;

  public SecurityActionHintRecordTask(SecurityActionHintRecordingService recordingService) {
    this.recordingService = recordingService;
  }

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.SECURITY_ACTION_RECORD_ISIN_CHANGE;
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    Double idUser = taskDataChange.getOldValueNumber();
    recordingService.run(taskDataChange.getIdEntity(), idUser == null ? null : idUser.intValue(),
        taskDataChange.getOldValueString());
  }
}
