package grafioschtrader.task.exec;

import java.util.List;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import grafiosch.BaseConstants;
import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.entities.Security;
import grafioschtrader.sector.SectorLoadRun;
import grafioschtrader.sector.SectorLoadService;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Weekly sector refresh and single-security requests from the task monitor or a security edit. Only installations with
 * sector classification enabled register this task in the monitor. A disabled cron still permits manual loads.
 */
@Component
@ConditionalOnProperty(prefix = "gt.use", name = "sector", havingValue = "true")
public class SecuritySectorLoadTask implements ITask {
  private static final Logger log = LoggerFactory.getLogger(SecuritySectorLoadTask.class);

  private final FeatureConfig features;
  private final TaskDataChangeJpaRepository tasks;
  private final SectorLoadService loads;

  public SecuritySectorLoadTask(FeatureConfig features, TaskDataChangeJpaRepository tasks, SectorLoadService loads) {
    this.features = features;
    this.tasks = tasks;
    this.loads = loads;
  }

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.SECURITY_SECTOR_LOAD;
  }

  @Override
  public List<String> getAllowedEntities() {
    return List.of("", Security.class.getSimpleName());
  }

  /** Submit the weekly load to the same worker queue as an administrator's request. */
  @Scheduled(cron = "${gt.sector.load.cron:0 43 4 * * SUN}", zone = BaseConstants.TIME_ZONE)
  public void loadSectors() {
    if (features.isSector()) {
      tasks.save(new TaskDataChange(getTaskType(), TaskDataExecPriority.PRIO_VERY_LOW));
    }
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    if (!features.isSector()) {
      return;
    }
    SectorLoadRun run;
    try {
      if (anotherRunIsRunning(taskDataChange)) {
        loads.defer(taskDataChange.getIdEntity());
        return;
      }
      run = loads.load(taskDataChange.getIdEntity());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TaskBackgroundException("gt.sector.load.failure", List.of(e.getClass().getSimpleName()), false);
    } catch (Exception e) {
      log.error("Sector load failed", e);
      throw new TaskBackgroundException("gt.sector.load.failure", List.of(e.getClass().getSimpleName()), false);
    }
    List<String> lines = run.diagnostics();
    log.info("Sector load {}", lines.isEmpty() ? "no provider requests" : String.join(" | ", lines));
    if (run.hasFailedSource()) {
      throw new TaskBackgroundException("gt.sector.source.no.usable", lines, false);
    }
  }

  private boolean anotherRunIsRunning(TaskDataChange current) {
    return tasks.findByIdTaskIn(List.of(getTaskType().getValue())).stream()
        .anyMatch(task -> task.getProgressStateType() == ProgressStateType.PROG_RUNNING
            && !Objects.equals(task.getIdTaskDataChange(), current.getIdTaskDataChange()));
  }
}
