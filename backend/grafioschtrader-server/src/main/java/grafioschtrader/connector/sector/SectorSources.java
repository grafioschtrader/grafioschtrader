package grafioschtrader.connector.sector;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import grafioschtrader.config.FeatureConfig;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.SectorSource;

/**
 * Deployment and provider switches shared by equity and composition connectors. The sources are a global parameter that
 * is read on each check, so a change by the administrator takes effect without a restart.
 */
@Component
public class SectorSources {

  /** What an administrator can switch on. The others are entries of users or the copy of a reference security. */
  public static final List<SectorSource> SELECTABLE = Stream.of(SectorSource.values())
      .filter(source -> !Set.of(SectorSource.MANUAL, SectorSource.HOLDINGS_FILE, SectorSource.PROXY).contains(source))
      .toList();

  private final FeatureConfig features;
  private final Supplier<Set<String>> enabled;

  @Autowired
  public SectorSources(FeatureConfig features, GlobalparametersService parameters) {
    this(features, parameters::getSectorSources);
  }

  /**
   * @param features deployment switches
   * @param enabled  supplies the names of the enabled sources in upper case
   */
  public SectorSources(FeatureConfig features, Supplier<Set<String>> enabled) {
    this.features = features;
    this.enabled = enabled;
  }

  /** True only for a configured source in a deployment with sector classification enabled. */
  public boolean includes(SectorSource source) {
    return features.isSector() && enabled.get().contains(source.name());
  }

  /** Sources the main administrator can still select, in the same order as in the global settings. */
  public List<String> unselectedNames() {
    if (!features.isSector()) {
      return List.of();
    }
    Set<String> selected = enabled.get();
    return SELECTABLE.stream().filter(source -> !selected.contains(source.name()))
        .filter(source -> source != SectorSource.GTNET || features.isGtnet()).map(Enum::name).toList();
  }
}
