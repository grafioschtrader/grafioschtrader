package grafioschtrader.connector.sector;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import grafioschtrader.types.SectorSource;

/**
 * Decides by the origin of a single field whether it may be passed on to a GTNet peer. A profile combines data of
 * several sources, so a rule per profile or issue would pass on data of a peer or of a provider that forbids it.
 */
@Component
public class SectorShareSources {

  /** What came from a peer stays here, and a proxy or a derived sector is a local decision. */
  private static final Set<SectorSource> NEVER_SHARED = Set.of(SectorSource.GTNET, SectorSource.PROXY,
      SectorSource.DERIVED);

  private static final String DEFAULT_SOURCES = "ishares,xtrackers,spdr,invesco,vaneck,amundi,landg,findb";

  private final Set<String> shared;

  public SectorShareSources(@Value("${gt.sector.gtnet.share.sources:" + DEFAULT_SOURCES + "}") String sources) {
    shared = Arrays.stream(sources.split(",")).map(String::trim).map(name -> name.toUpperCase(Locale.ROOT))
        .collect(Collectors.toUnmodifiableSet());
  }

  /**
   * @param source origin of a field, null when it is not known
   * @return true only for a known source the administrator shares
   */
  public boolean includes(SectorSource source) {
    return source != null && !NEVER_SHARED.contains(source) && shared.contains(source.name());
  }

  /** A name read from an uploaded file is a text of a user and stays here even if its weights are shared. */
  public boolean includesName(SectorSource source) {
    return source != SectorSource.HOLDINGS_FILE && includes(source);
  }
}
