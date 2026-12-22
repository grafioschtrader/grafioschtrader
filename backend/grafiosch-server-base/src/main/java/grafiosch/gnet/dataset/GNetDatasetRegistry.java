package grafiosch.gnet.dataset;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetEntity;
import grafiosch.gnet.ExchangeKindTypeRegistry;
import grafiosch.gnet.IExchangeKindType;

/**
 * Knows every dataset this instance can answer. It checks the registrations at startup, finds the provider of a query
 * and writes the announcement of the own entry.
 */
@Component
public class GNetDatasetRegistry implements SmartInitializingSingleton {

  private static final Logger log = LoggerFactory.getLogger(GNetDatasetRegistry.class);

  /** Resolved after all beans exist, because the providers use the repositories, one of which uses this registry. */
  private final ObjectProvider<IGNetDatasetProvider<?, ?>> discoveredProviders;

  private final ExchangeKindTypeRegistry exchangeKindRegistry;

  /** The providers by dataset name and version. */
  private volatile Map<String, Map<Integer, IGNetDatasetProvider<?, ?>>> providers = Map.of();

  public GNetDatasetRegistry(ObjectProvider<IGNetDatasetProvider<?, ?>> discoveredProviders,
      ExchangeKindTypeRegistry exchangeKindRegistry) {
    this.discoveredProviders = discoveredProviders;
    this.exchangeKindRegistry = exchangeKindRegistry;
  }

  @Override
  public void afterSingletonsInstantiated() {
    register(discoveredProviders.orderedStream().toList());
  }

  /**
   * Checks and takes over the providers. A wrong registration stops the start, because it would otherwise show only
   * when a peer asks.
   *
   * @param discovered all providers of the application
   * @throws IllegalStateException for an invalid name or version, a duplicate, two kinds for one name, an unregistered
   *                               kind, or an announcement that does not fit the column
   */
  void register(List<IGNetDatasetProvider<?, ?>> discovered) {
    Map<String, Map<Integer, IGNetDatasetProvider<?, ?>>> byName = new HashMap<>();
    Map<Byte, List<GNetDatasetAnnouncement>> byKind = new HashMap<>();
    for (IGNetDatasetProvider<?, ?> provider : discovered) {
      GNetDataset<?, ?> dataset = provider.dataset();
      check(GNetDataset.isValidName(dataset.name()) && dataset.version() > 0, dataset,
          "has an invalid name or version");
      check(exchangeKindRegistry.getByValue(dataset.kind().getValue()) == dataset.kind(), dataset,
          "belongs to an unregistered exchange kind");
      Map<Integer, IGNetDatasetProvider<?, ?>> versions = byName.computeIfAbsent(dataset.name(), _ -> new TreeMap<>());
      check(versions.values().stream().allMatch(other -> other.dataset().kind() == dataset.kind()), dataset,
          "is registered for two exchange kinds");
      check(versions.put(dataset.version(), provider) == null, dataset, "is registered twice");
      byKind.computeIfAbsent(dataset.kind().getValue(), _ -> new ArrayList<>())
          .add(new GNetDatasetAnnouncement(dataset.name(), dataset.version()));
    }
    byKind.forEach((kind, announcements) -> {
      if (GNetDatasetAnnouncement.join(announcements).length() > GNetDatasetAnnouncement.MAX_LENGTH) {
        throw new IllegalStateException("The datasets of exchange kind " + kind + " do not fit into the announcement");
      }
    });
    providers = Map.copyOf(byName);
    log.info("Registered {} GTNet datasets", discovered.size());
  }

  private static void check(boolean valid, GNetDataset<?, ?> dataset, String problem) {
    if (!valid) {
      throw new IllegalStateException("GTNet dataset " + dataset.name() + ":" + dataset.version() + " " + problem);
    }
  }

  /** @return every registered provider, whether it is available now or not */
  public List<IGNetDatasetProvider<?, ?>> getAllProviders() {
    return providers.values().stream().flatMap(versions -> versions.values().stream()).toList();
  }

  /**
   * The available versions of one dataset.
   *
   * @param name the dataset name
   * @return the providers by version, empty when the dataset is unknown or switched off
   */
  public Map<Integer, IGNetDatasetProvider<?, ?>> findAvailable(String name) {
    Map<Integer, IGNetDatasetProvider<?, ?>> available = new TreeMap<>(
        Optional.ofNullable(name).map(providers::get).orElse(Map.of()));
    available.values().removeIf(provider -> !provider.isAvailable());
    return available;
  }

  /**
   * Writes the announcement of the own entry: for each exchange kind the datasets that can be answered now. Called at
   * startup and with every save that can create or change an own entity, so a kind is never published without its
   * datasets.
   *
   * @param myEntry the own entry, changed in place and not saved
   * @return true when at least one entity changed
   */
  public boolean publish(GNet myEntry) {
    boolean changed = false;
    for (GNetEntity entity : myEntry.getGnetEntities()) {
      IExchangeKindType kind = exchangeKindRegistry.getByValue(entity.getEntityKindValue());
      String datasets = GNetDatasetAnnouncement
          .join(getAllProviders().stream().filter(IGNetDatasetProvider::isAvailable).map(IGNetDatasetProvider::dataset)
              .filter(dataset -> dataset.kind() == kind)
              .map(dataset -> new GNetDatasetAnnouncement(dataset.name(), dataset.version())).toList());
      if (!Objects.equals(datasets, entity.getDatasets())) {
        entity.setDatasets(datasets);
        changed = true;
      }
    }
    return changed;
  }
}
