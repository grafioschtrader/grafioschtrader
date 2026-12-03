package grafioschtrader.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import grafioschtrader.entities.AlgoSimulationRunLog;
import grafioschtrader.repository.AlgoSimulationRunLogJpaRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Read access to the simulation run log for administrators. The log is anonymous runtime statistics of the replays of
 * the whole instance, written by the replay alone, so there is no write endpoint.
 */
@RestController
@RequestMapping(RequestGTMappings.ALGO_SIMULATION_RUN_LOG_MAP)
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = RequestGTMappings.ALGO_SIMULATION_RUN_LOG, description = """
    Simulation run log: one anonymous row per replay request with its start profile and its measured outcome. Only
    for administrators.""")
public class AlgoSimulationRunLogResource {

  private final AlgoSimulationRunLogJpaRepository runLogs;

  public AlgoSimulationRunLogResource(AlgoSimulationRunLogJpaRepository runLogs) {
    this.runLogs = runLogs;
  }

  @Operation(summary = "Returns the newest rows of the simulation run log", description = """
      At most 5000 rows, newest first in the stable order finishedAt, idRunLog. The retention period bounds their age.
      Only for administrators.""", tags = { RequestGTMappings.ALGO_SIMULATION_RUN_LOG })
  @GetMapping(produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<AlgoSimulationRunLog>> getRunLog() {
    return ResponseEntity.ok(runLogs.findTop5000ByOrderByFinishedAtDescIdRunLogDesc());
  }
}
