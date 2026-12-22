package grafioschtrader.config;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import grafiosch.common.GlobalparameterListRegistry;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.connector.sector.SectorShareSources;
import grafioschtrader.connector.sector.SectorSources;
import grafioschtrader.types.FundamentalSource;

/**
 * Registers the global parameters of Grafioschtrader whose value is a selection of data sources, so that the global
 * settings offer the sources and refuse any other name.
 */
public abstract class GlobalparameterListConfig {

  private GlobalparameterListConfig() {
  }

  public static void initialize() {
    GlobalparameterListRegistry.register(GlobalParamKeyDefault.GLOB_KEY_SECTOR_SOURCES,
        names(SectorSources.SELECTABLE));
    GlobalparameterListRegistry.register(GlobalParamKeyDefault.GLOB_KEY_SECTOR_GTNET_SHARE_SOURCES,
        names(SectorShareSources.SELECTABLE));
    GlobalparameterListRegistry.register(GlobalParamKeyDefault.GLOB_KEY_FUNDAMENTAL_SOURCES,
        names(Arrays.asList(FundamentalSource.values())));
  }

  private static List<String> names(List<? extends Enum<?>> sources) {
    return sources.stream().map(source -> source.name().toLowerCase(Locale.ROOT)).toList();
  }
}
