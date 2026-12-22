package grafiosch.gnet.dataset;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

import grafiosch.gnet.dataset.GNetDatasetResult.Scope;

/**
 * What one run of a consumer has learned about its peers, so that a refusal is not provoked again and a slow peer holds
 * the run up only once. The caller creates it per run and passes it on. It is deliberately not a bean, so runs at the
 * same time do not share failures, and it is used by one thread only.
 */
public class GNetDatasetSession {

  private record KindKey(Integer idGNet, Byte kind) {
  }

  private record DatasetKey(Integer idGNet, String dataset) {
  }

  private final long deadlineNanos;

  private final Set<Integer> skippedPeers = new HashSet<>();

  private final Set<KindKey> skippedKinds = new HashSet<>();

  private final Set<DatasetKey> skippedDatasets = new HashSet<>();

  /**
   * @param limit the time after which no further query is sent
   */
  public GNetDatasetSession(Duration limit) {
    this.deadlineNanos = System.nanoTime() + limit.toNanos();
  }

  /** @return true when the time of this run is used up */
  public boolean isExpired() {
    return System.nanoTime() - deadlineNanos >= 0;
  }

  boolean skips(Integer idGNet, GNetDatasetContract<?, ?> contract) {
    return skippedPeers.contains(idGNet) || skippedKinds.contains(new KindKey(idGNet, contract.kind().getValue()))
        || skippedDatasets.contains(new DatasetKey(idGNet, contract.name()));
  }

  void remember(Integer idGNet, GNetDataset<?, ?> dataset, Scope scope) {
    switch (scope) {
    case PEER -> skippedPeers.add(idGNet);
    case KIND -> skippedKinds.add(new KindKey(idGNet, dataset.kind().getValue()));
    case DATASET -> skippedDatasets.add(new DatasetKey(idGNet, dataset.name()));
    case SIZE, QUERY -> {
      // The peer is still asked
    }
    }
  }
}
