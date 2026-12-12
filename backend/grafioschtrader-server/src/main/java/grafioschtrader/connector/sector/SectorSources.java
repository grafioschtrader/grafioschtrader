package grafioschtrader.connector.sector;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import grafioschtrader.config.FeatureConfig;
import grafioschtrader.types.SectorSource;

/** Deployment and provider switches shared by equity and composition connectors. */
@Component
public class SectorSources {

  private final FeatureConfig features;
  private final Set<String> enabled;

  public SectorSources(FeatureConfig features, @Value("${gt.sector.sources:derived,yahoo}") String sources) {
    this.features = features;
    enabled = Arrays.stream(sources.split(",")).map(String::trim).map(name -> name.toUpperCase(Locale.ROOT))
        .collect(Collectors.toUnmodifiableSet());
  }

  /** True only for a configured source in a deployment with sector classification enabled. */
  public boolean includes(SectorSource source) {
    return features.isSector() && enabled.contains(source.name());
  }
}
