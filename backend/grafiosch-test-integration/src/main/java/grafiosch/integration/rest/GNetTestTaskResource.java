package grafiosch.integration.rest;

import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessageAttempt;
import grafiosch.entities.TaskDataChange;
import grafiosch.gnet.GNetServerOnlineStatusTypes;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetMessageAttemptJpaRepository;
import grafiosch.task.TaskExecutionService;

/**
 * Deterministic controls for the two-peer browser and protocol tests. It is absent from every non-e2e runtime.
 *
 * Both endpoints exist because the peers run with the background worker disabled: a task is executed when the test asks
 * for it rather than when a 15 second poll happens to pick it up. It also offers test-only state controls and direct
 * entity reads, while production exposes only the administrator-facing attempt view.
 */
@Profile("e2e")
@RestController
@RequestMapping("/api/integration-gtnet-test")
@PreAuthorize("hasRole('ADMIN')")
public class GNetTestTaskResource {

  private final TaskExecutionService taskExecutionService;
  private final GNetMessageAttemptJpaRepository gnetMessageAttemptJpaRepository;
  private final GNetJpaRepository gnetJpaRepository;

  public GNetTestTaskResource(TaskExecutionService taskExecutionService,
      GNetMessageAttemptJpaRepository gnetMessageAttemptJpaRepository, GNetJpaRepository gnetJpaRepository) {
    this.taskExecutionService = taskExecutionService;
    this.gnetMessageAttemptJpaRepository = gnetMessageAttemptJpaRepository;
    this.gnetJpaRepository = gnetJpaRepository;
  }

  /**
   * Runs one queued task synchronously through the production lifecycle.
   *
   * @param idTaskDataChange the queued task row to execute
   * @return the task row in its final state
   */
  @PostMapping("/tasks/{idTaskDataChange}/run")
  public TaskDataChange runTask(@PathVariable Integer idTaskDataChange) throws InterruptedException {
    return taskExecutionService.executeWithTimeout(idTaskDataChange);
  }

  /**
   * Returns the delivery attempts recorded for one message, so a test can assert that a future-dated announcement moved
   * from unsent to sent, and that an unreachable peer leaves its attempt unsent.
   *
   * @param idGNetMessage the message whose attempts are requested
   * @return every attempt row of that message, sent and unsent
   */
  @GetMapping("/messages/{idGNetMessage}/attempts")
  public List<GNetMessageAttempt> getAttempts(@PathVariable Integer idGNetMessage) {
    return gnetMessageAttemptJpaRepository.findByIdGNetMessage(idGNetMessage);
  }

  /** Changes one remote's online status so terminal delivery paths can be staged without stopping a peer process. */
  @PostMapping("/peers/{idGNet}/online-status/{status}")
  public GNet setOnlineStatus(@PathVariable Integer idGNet, @PathVariable byte status) {
    GNet peer = gnetJpaRepository.findById(idGNet).orElseThrow();
    peer.setServerOnline(GNetServerOnlineStatusTypes.getGNetServerOnlineStatusType(status));
    return gnetJpaRepository.save(peer);
  }
}
