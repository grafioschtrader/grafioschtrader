package grafioschtrader.connector.sector;

import java.time.Duration;
import java.util.List;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SectorSource;

/** Supplies the holdings or the sector distribution of one fund without changing any persistent data. */
public interface IFundCompositionConnector {
  SectorSource getSectorSource();

  boolean isAvailable();

  /** A source must identify the fund before a request is issued. */
  boolean supports(Security fund, SecuritySectorConfig config);

  /** A provider may publish different datasets for different asset classes. */
  default boolean supports(Security fund, SecuritySectorConfig config, String dataset) {
    return supports(fund, config);
  }

  static boolean isCommodity(Security fund) {
    return fund.getAssetClass() != null && fund.getAssetClass().getCategoryType() == AssetclassType.COMMODITIES;
  }

  /** Only these public instruments may be looked up by a commodity provider. */
  static boolean publicCommodityFund(Security fund) {
    return fund.getIdTenantPrivate() == null && isCommodity(fund)
        && switch (fund.getAssetClass().getSpecialInvestmentInstrument()) {
        case ETF, MUTUAL_FUND, PENSION_FUNDS, ISSUER_RISK_PRODUCT -> true;
        case null, default -> false;
        };
  }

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
