package grafiosch.gnet.dataset;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import grafiosch.gnet.IExchangeKindType;

/**
 * All versions of one dataset a consumer can read. Peers are updated at different times, so each of them is asked in
 * the highest version both sides support.
 *
 * @param readers one reader per version; all of the same dataset name and exchange kind
 */
public record GNetDatasetContract<I, M>(List<GNetDatasetReader<I, M, ?, ?>> readers) {

  /**
   * @throws IllegalArgumentException when there is no reader, or when the readers differ in name or kind or repeat a
   *                                  version
   */
  public GNetDatasetContract {
    if (readers == null || readers.isEmpty()) {
      throw new IllegalArgumentException("A dataset contract needs at least one reader");
    }
    readers = List.copyOf(readers);
    GNetDataset<?, ?> first = readers.getFirst().dataset();
    Set<Integer> versions = new HashSet<>();
    for (GNetDatasetReader<I, M, ?, ?> reader : readers) {
      GNetDataset<?, ?> dataset = reader.dataset();
      if (!dataset.name().equals(first.name()) || dataset.kind() != first.kind()) {
        throw new IllegalArgumentException("The readers of " + first.name() + " differ in name or exchange kind");
      }
      if (!versions.add(dataset.version())) {
        throw new IllegalArgumentException(first.name() + " has two readers of version " + dataset.version());
      }
    }
  }

  /** @return the dataset name all versions share */
  public String name() {
    return readers.getFirst().dataset().name();
  }

  /** @return the exchange kind all versions belong to */
  public IExchangeKindType kind() {
    return readers.getFirst().dataset().kind();
  }

  /**
   * The reader of the highest version a peer offers as well.
   *
   * @param offeredVersions the versions of this dataset the peer announced
   * @return the reader to ask the peer with, empty when there is no common version
   */
  public Optional<GNetDatasetReader<I, M, ?, ?>> readerFor(Collection<Integer> offeredVersions) {
    return readers.stream().filter(reader -> offeredVersions.contains(reader.dataset().version()))
        .max(Comparator.comparingInt(reader -> reader.dataset().version()));
  }
}
