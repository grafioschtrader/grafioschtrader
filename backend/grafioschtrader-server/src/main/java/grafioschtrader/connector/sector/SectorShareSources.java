package grafioschtrader.connector.sector;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import grafioschtrader.service.GlobalparametersService;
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

  /** What an administrator can release. */
  public static final List<SectorSource> SELECTABLE = Stream.of(SectorSource.values())
      .filter(source -> !NEVER_SHARED.contains(source)).toList();

  private final Supplier<Set<String>> shared;

  @Autowired
  public SectorShareSources(GlobalparametersService parameters) {
    this(parameters::getSectorGTNetShareSources);
  }

  /** @param shared supplies the names of the shared sources in upper case, read on each check */
  public SectorShareSources(Supplier<Set<String>> shared) {
    this.shared = shared;
  }

  /**
   * @param source origin of a field, null when it is not known
   * @return true only for a known source the administrator shares
   */
  public boolean includes(SectorSource source) {
    return source != null && !NEVER_SHARED.contains(source) && shared.get().contains(source.name());
  }

  /** A name read from an uploaded file is a text of a user and stays here even if its weights are shared. */
  public boolean includesName(SectorSource source) {
    return source != SectorSource.HOLDINGS_FILE && includes(source);
  }
}
