package grafioschtrader.task.exec;

import org.springframework.stereotype.Component;

import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafioschtrader.service.SecurityActionHintRecordingService;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Records the steps an administrator has chosen from one case of the work list. The entity is the case, the old value
 * number the administrator and the old value string the revision of the choice, which is stored with the case. It runs
 * in the main queue, one case after the other and before the price loads the recording of the successors enqueues.
 */
@Component
public class SecurityActionHintRecordTask implements ITask {

  private final SecurityActionHintRecordingService recordingService;

  public SecurityActionHintRecordTask(SecurityActionHintRecordingService recordingService) {
    this.recordingService = recordingService;
  }

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.SECURITY_ACTION_RECORD_STEP;
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    Double idUser = taskDataChange.getOldValueNumber();
    recordingService.run(taskDataChange.getIdEntity(), idUser == null ? null : idUser.intValue(),
        taskDataChange.getOldValueString());
  }
}
