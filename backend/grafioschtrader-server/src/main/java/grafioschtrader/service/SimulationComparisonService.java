package grafioschtrader.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import grafiosch.entities.User;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Tenant;
import grafioschtrader.repository.AlgoTopJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;

/**
 * Collects the latest historical replay of every simulation environment of the main tenant, so that their results can
 * be compared side by side. An environment keeps only one replay, so comparing two variants of a strategy means
 * comparing two environments.
 */
@Service
public class SimulationComparisonService {

  private final AlgoHistoricalReplayService replayService;
  private final TenantJpaRepository tenantJpaRepository;
  private final AlgoTopJpaRepository algoTopJpaRepository;

  public SimulationComparisonService(AlgoHistoricalReplayService replayService,
      TenantJpaRepository tenantJpaRepository, AlgoTopJpaRepository algoTopJpaRepository) {
    this.replayService = replayService;
    this.tenantJpaRepository = tenantJpaRepository;
    this.algoTopJpaRepository = algoTopJpaRepository;
  }

  /**
   * The rows of the comparison. Reading the run through the replay service marks a run whose worker has disappeared as
   * interrupted, so a stale running state is never shown as progress.
   *
   * @return one row per environment of the caller's main tenant that has been replayed at least once; empty inside a
   *         simulation environment, which has no environments of its own
   */
  public List<SimulationComparisonRow> getComparison() {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    List<Tenant> simulations = tenantJpaRepository.findByIdParentTenant(user.getActualIdTenant());
    Map<Integer, String> algoTopNames = algoTopNames(simulations);
    List<SimulationComparisonRow> rows = new ArrayList<>();
    for (Tenant simulation : simulations) {
      replayService.status(simulation.getIdTenant()).ifPresent(run -> rows
          .add(SimulationComparisonRow.of(simulation, algoTopNames.get(simulation.getIdAlgoTop()), run)));
    }
    return rows;
  }

  private Map<Integer, String> algoTopNames(List<Tenant> simulations) {
    List<Integer> ids = simulations.stream().map(Tenant::getIdAlgoTop).filter(Objects::nonNull).distinct().toList();
    return algoTopJpaRepository.findAllById(ids).stream()
        .collect(Collectors.toMap(AlgoTop::getIdAlgoAssetclassSecurity, AlgoTop::getName, (a, _) -> a));
  }
}
