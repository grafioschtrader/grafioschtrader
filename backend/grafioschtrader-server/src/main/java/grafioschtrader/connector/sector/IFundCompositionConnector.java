package grafioschtrader.connector.sector;

import java.time.Duration;
import java.util.List;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.types.SectorSource;

/** Supplies the holdings or the sector distribution of one fund without changing any persistent data. */
public interface IFundCompositionConnector {
  SectorSource getSectorSource();

  boolean isAvailable();

  /** A source must identify the fund before a request is issued. */
  boolean supports(Security fund, SecuritySectorConfig config);

  /** Names of independently requested datasets, in preference order. */
  default List<String> getDatasets() {
    return List.of("holdings");
  }

  /**
   * Loads the primary dataset of a supported fund.
   *
   * @param fund   public instrument with its exchange and asset class
   * @param config configuration snapshot taken before download
   * @return raw contents including the original weight units, or the failure outcome
   * @throws Exception if the provider cannot be reached or the load is cancelled
   */
  CompositionAnswer load(Security fund, SecuritySectorConfig config) throws Exception;

  /** Loads an individual dataset, allowing an unsuccessful holdings request to fall back to an aggregate. */
  default CompositionAnswer load(Security fund, SecuritySectorConfig config, String dataset) throws Exception {
    return load(fund, config);
  }

  /** Minimum interval between two requests to the same provider. */
  Duration getPause();

  /** Key failures disable only this provider for the remainder of the current run. */
  default boolean stopsSource(CompositionAnswer answer) {
    return answer.httpStatus() == 401 || answer.httpStatus() == 403;
  }
}
