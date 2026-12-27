import { ConfigurationWithLogin } from '../../lib/login/model/configuration-with-login';

/**
 * Extended configuration interface for GrafioschTrader-specific login settings.
 *
 * <p>This interface extends the base ConfigurationWithLogin to include trading application-specific
 * configuration data such as cryptocurrency support, currency precision settings, and tenant-level
 * period locking configuration.</p>
 */
export interface ConfigurationWithLoginGT extends ConfigurationWithLogin {
  /**
   * List of supported cryptocurrencies for trading operations.
   *
   * <p>Contains the cryptocurrencies that the application supports for trading,
   * portfolio management, and price tracking. This list is used by the frontend
   * to validate and display available cryptocurrency options.</p>
   */
  cryptocurrencies: string[];

  /**
   * Earliest trading day that GT supports for transactions and historical prices (ISO date string, e.g. "2000-01-03").
   */
  oldestTradingDay: string;

  /**
   * Currency-specific decimal precision configuration.
   * Certain currencies have a deviation different from two decimal places.
   * This mapping provides the correct precision for each currency.
   */
  currencyPrecision: { [currency: string]: number };

  /**
   * Tenant-level closed-until date for transaction period locking (ISO date string).
   *
   * <p>Transactions on or before this date are protected from modification at the tenant level.
   * Individual portfolios can override this with their own closedUntil value, which takes priority.
   * If both portfolio and tenant closedUntil are null, there is no date restriction.</p>
   */
  tenantClosedUntil: string | null;

  /**
   * Connector / asset class compatibility enforcement mode (gt.force.connector.match):
   * 0 = off, 1 = server-side enforcement, 2 = server-side + frontend dropdown pre-filter.
   * Mode 2 makes the connector dropdown call the backend with the security/currencypair context
   * so it can hide incompatible connectors.
   */
  forceConnectorMatch: number;

  /**
   * True when an administrator has switched on the estimate of the disposal costs of the hypothetical sale from the
   * fee and tax models (gt.disposal.cost.estimate). Shows the dealer country input and offers the tenant switch.
   */
  disposalCostEstimate: boolean;

  /**
   * Whether this tenant keeps the disposal cost estimate switched on. Together with disposalCostEstimate it shows the
   * disposal cost columns and the exempt investor input.
   */
  tenantDisposalCostEstimate: boolean;

  /**
   * True only for the main administrator while the API key of FRED is missing and the reminder is switched on
   * (gt.fred.apikey.reminder).
   */
  fredApiKeyReminder: boolean;

  /** Translation keys of optional sources the main administrator can review in the FRED reminder. */
  unselectedSectorSources?: string[];

  /**
   * The import platform of this instance holding the GT authored import templates (receipt PDFs, transaction
   * CSV export), chosen by an administrator. Null when no platform is configured.
   */
  gtImportPlatformId: number | null;

  /**
   * Whether this tenant opted in to those templates. Together with a configured gtImportPlatformId it makes the
   * transaction import entry points offer the "use GT platform" choice.
   */
  useGtImportTemplates: boolean;

  /**
   * True when at least one GTNet peer is configured to exchange historical price data.
   * Used to pre-check the historical send/receive checkboxes on the Security/Currencypair create form.
   * False when GTNet is globally disabled.
   */
  gtNetHasHistoricalExchangePeer: boolean;

  /**
   * True when at least one GTNet peer is configured to exchange intraday (last price) data.
   * Used to pre-check the lastprice send/receive checkboxes on the Security/Currencypair create form.
   * False when GTNet is globally disabled.
   */
  gtNetHasLastpriceExchangePeer: boolean;
}
