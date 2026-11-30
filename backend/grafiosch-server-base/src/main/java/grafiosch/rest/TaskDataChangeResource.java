package grafiosch.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import grafiosch.dto.TaskDataChangeFormConstraints;
import grafiosch.entities.TaskDataChange;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.task.TaskExecutionService;
import grafiosch.types.ProgressStateType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping(RequestMappings.TASK_DATA_CHANGE_MAP)
@Tag(name = RequestMappings.TASK_DATA_CHANGE, description = "Controller for task data change")
public class TaskDataChangeResource extends UpdateCreateDeleteAuditResource<TaskDataChange> {

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private TaskExecutionService taskExecutionService;

  @Operation(summary = "Get all background tasks", description = "Retrieves a list of background tasks with their current status and execution details. "
      + "Optionally filter by specific task IDs using the idTasks parameter.", tags = {
          RequestMappings.TASK_DATA_CHANGE })
  @GetMapping(produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<TaskDataChange>> getAllTaskDataChange(
      @Parameter(description = "Comma-separated list of task IDs to filter by (e.g., '0,1,5,20'). "
          + "If not provided, all tasks are returned.") @RequestParam(required = false) List<Byte> idTasks) {
    if (idTasks == null || idTasks.isEmpty()) {
      return new ResponseEntity<>(taskDataChangeJpaRepository.findAll(), HttpStatus.OK);
    }
    return new ResponseEntity<>(taskDataChangeJpaRepository.findByIdTaskIn(idTasks), HttpStatus.OK);
  }

  @Operation(summary = "Get task form constraints", description = "Returns validation constraints and configuration options for task creation and editing forms", tags = {
      RequestMappings.TASK_DATA_CHANGE })
  @GetMapping(value = "/taskdatachangeconstraints", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<TaskDataChangeFormConstraints> getFormConstraints() {
    return new ResponseEntity<>(taskDataChangeJpaRepository.getFormConstraints(), HttpStatus.OK);
  }

  @Override
  @Operation(summary = "Delete background task", description = "Removes a background task from the queue. Running tasks cannot be deleted and must be interrupted first. Requires administrator rights.", tags = {
      RequestMappings.TASK_DATA_CHANGE })
  @DeleteMapping(value = "/{idTaskDataChange}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Void> deleteResource(@PathVariable final Integer idTaskDataChange) {
    taskDataChangeJpaRepository.removeByIdTaskDataChangeAndProgressStateTypeNot(idTaskDataChange,
        ProgressStateType.PROG_RUNNING.getValue());
    logAndAudit(TaskDataChange.class, idTaskDataChange);
    return ResponseEntity.noContent().build();
  }

  @Operation(summary = "Interrupt running task", description = "Attempts to cancel a currently executing background task if the task type supports interruption. Requires administrator rights.", tags = {
      RequestMappings.TASK_DATA_CHANGE })
  @PatchMapping(path = "/interruptingrunningjob/{idTaskDataChange}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Boolean> interruptingRunningJob(@PathVariable final Integer idTaskDataChange) {
    return new ResponseEntity<>(taskExecutionService.interruptingRunningJob(idTaskDataChange), HttpStatus.OK);
  }

  @Override
  protected UpdateCreateJpaRepository<TaskDataChange> getUpdateCreateJpaRepository() {
    return taskDataChangeJpaRepository;
  }

  @Operation(summary = "Delete all cleaned zombie tasks", description = "Deletes only tasks in the Zombie/cleaned up state across all queues, regardless of monitor filters. Requires administrator rights.", tags = {
      RequestMappings.TASK_DATA_CHANGE })
  @DeleteMapping(value = "/zombiecleaned", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Integer> deleteCleanedZombieTasks() {
    int deleted = taskDataChangeJpaRepository.deleteByProgressState(ProgressStateType.PROG_ZOMBIE_CLEANED.getValue());
    if (deleted > 0) {
      logAndAudit(TaskDataChange.class, null);
    }
    return ResponseEntity.ok(deleted);
  }

}
