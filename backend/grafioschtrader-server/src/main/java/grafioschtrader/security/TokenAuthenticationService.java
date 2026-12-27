package grafioschtrader.security;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.BaseConstants;
import grafiosch.dto.ConfigurationWithLogin;
import grafiosch.entities.User;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.security.TokenAuthentication;
import grafiosch.security.UserAuthentication;
import grafioschtrader.GlobalConstants;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.connector.instrument.fred.FredFeedConnector;
import grafioschtrader.connector.sector.SectorSources;
import grafioschtrader.entities.Tenant;
import grafioschtrader.gtnet.GTNetExchangeKindType;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.service.GlobalparametersService;
import jakarta.transaction.Transactional;

/**
 * JWT token authentication service implementation for GrafioschTrader application.
 *
 * <p>
 * This service extends the base TokenAuthentication class to provide application-specific authentication and
 * configuration functionality. It handles JWT token validation for both HTTP requests and WebSocket connections, and
 * provides comprehensive configuration data tailored for the trading application.
 * </p>
 *
 * <h3>Authentication Support:</h3>
 * <ul>
 * <li><strong>HTTP Authentication:</strong> Standard JWT token validation for REST APIs</li>
 * <li><strong>WebSocket Authentication:</strong> STOMP header-based token validation</li>
 * <li><strong>Configuration Delivery:</strong> Trading-specific frontend configuration</li>
 * </ul>
 *
 * <h3>Configuration Features:</h3>
 * <p>
 * Provides specialized configuration data including currency precision settings, feature toggles for partially
 * implemented functionality, supported cryptocurrencies, and field size constraints specific to the trading
 * application.
 * </p>
 */
@Service
public class TokenAuthenticationService extends TokenAuthentication {

  @Autowired
  private FeatureConfig featureConfig;

  @Autowired
  private GlobalparametersService globalparametersService;

  @Autowired
  private TenantJpaRepository tenantJpaRepository;

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private FredFeedConnector fredFeedConnector;

  @Autowired
  private SectorSources sectorSources;

  /**
   * Generates authentication from STOMP WebSocket connection headers.
   *
   * <p>
   * This method handles JWT token authentication for WebSocket connections using STOMP protocol. It extracts the
   * authentication token from the native headers and validates it to create an Authentication object for WebSocket
   * session security.
   * </p>
   *
   * <h3>Usage:</h3>
   * <p>
   * Used by WebSocket interceptors and handlers to authenticate STOMP connections, enabling secure real-time
   * communication for trading data, notifications, and live updates.
   * </p>
   *
   * @param message  the WebSocket message containing connection information
   * @param accessor STOMP header accessor for extracting authentication headers
   * @return Authentication object if token is valid, null if authentication fails
   */
  public Authentication generateAuthenticationFromStompHeader(org.springframework.messaging.Message<?> message,
      StompHeaderAccessor accessor) {

    // if (StompCommand.CONNECT.equals(accessor.getCommand())) {
    final String token = accessor.getFirstNativeHeader(AUTH_HEADER_NAME);

    if (token == null || token.isEmpty()) {
      return null;
    }
    return jwtTokenHandler.parseUserFromToken(token).map(UserAuthentication::new).orElse(null);
    // }
    // return null;

  }

  @Override
  @Transactional
  public ConfigurationWithLogin getConfigurationWithLogin(boolean uiShowMyProperty, String mostPrivilegedRole,
      boolean passwordRegexOk, Integer idTenant) {
    Tenant tenant = (idTenant != null) ? tenantJpaRepository.findById(idTenant).orElse(null) : null;
    LocalDate tenantClosedUntil = (tenant != null) ? tenant.getClosedUntil() : null;
    boolean useGtImportTemplates = (tenant != null) && tenant.isUseGtImportTemplates();
    ConfigurationWithLoginGT configurationWithLogin = new ConfigurationWithLoginGT(getAllEntitiyNamesWithTheirKeys(),
        getGlobalConstantsFieldsByFieldPrefix(GlobalConstants.class, "FIELD_SIZE"), uiShowMyProperty,
        mostPrivilegedRole, passwordRegexOk, globalparametersService.getCurrencyPrecision(),
        getGlobalConstantsFieldsByFieldPrefix(GlobalConstants.class, "FID"), featureConfig.getEnabledFeatures(),
        tenantClosedUntil, globalparametersService.getGtImportPlatformId(), useGtImportTemplates);
    // gnetLogEnabled is set by TokenAuthentication.addJwtTokenToHeader, together with the GTNET feature flag.
    configurationWithLogin.forceConnectorMatch = globalparametersService.getForceConnectorMatch();
    configurationWithLogin.disposalCostEstimate = globalparametersService.isDisposalCostEstimate();
    configurationWithLogin.tenantDisposalCostEstimate = (tenant != null) && tenant.isDisposalCostEstimate();
    boolean gtNetEnabled = featureConfig.isGtnet();
    configurationWithLogin.gtNetHasHistoricalExchangePeer = gtNetEnabled
        && gnetJpaRepository.existsExchangePeerByEntityKind(GTNetExchangeKindType.HISTORICAL_PRICES.getValue());
    configurationWithLogin.gtNetHasLastpriceExchangePeer = gtNetEnabled
        && gnetJpaRepository.existsExchangePeerByEntityKind(GTNetExchangeKindType.LAST_PRICE.getValue());
    return configurationWithLogin;
  }

  /** The reminder needs the main view, so it waits for the tenant and for a password that meets the rules. */
  @Override
  protected void completeMainAdminConfiguration(User user, ConfigurationWithLogin configuration) {
    var login = (ConfigurationWithLoginGT) configuration;
    login.fredApiKeyReminder = user.getIdTenant() != null && configuration.passwordRegexOk
        && globalparametersService.isFredApiKeyReminder() && !fredFeedConnector.isActivated();
    if (login.fredApiKeyReminder) {
      login.unselectedSectorSources = sectorSources.unselectedNames();
    }
  }

  /**
   * Extended configuration class for GrafioschTrader-specific login settings.
   *
   * <p>
   * This inner class extends the base ConfigurationWithLogin to include trading application-specific configuration data
   * such as feature toggles, cryptocurrency support, and currency precision settings.
   * </p>
   */
  static class ConfigurationWithLoginGT extends ConfigurationWithLogin {
    /**
     * List of supported cryptocurrencies for trading operations.
     *
     * <p>
     * Contains the cryptocurrencies that the application supports for trading, portfolio management, and price
     * tracking. This list is used by the frontend to validate and display available cryptocurrency options.
     * </p>
     */
    public final List<String> cryptocurrencies = GlobalConstants.CRYPTO_CURRENCY_SUPPORTED;
    /**
     * Earliest trading day that GT supports for transactions and historical prices. Passed to the frontend so hardcoded
     * dates can be avoided.
     */
    public final String oldestTradingDay = GlobalConstants.OLDEST_TRADING_DAY;
    /**
     * Certain currencies have a deviation different of two decimal places. This should be made known here.
     */
    public final Map<String, Integer> currencyPrecision;

    /**
     * Tenant-level closed-until date for transaction period locking.
     *
     * <p>
     * Transactions on or before this date are protected from modification at the tenant level. Individual portfolios
     * can override this with their own closedUntil value, which takes priority. If both portfolio and tenant
     * closedUntil are null, there is no date restriction.
     * </p>
     */
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
    public final LocalDate tenantClosedUntil;

    /**
     * The import platform of this instance holding the GT authored import templates, chosen by an administrator (global
     * parameter {@link grafioschtrader.GlobalParamKeyDefault#GLOB_KEY_GT_IMPORT_PLATFORM_ID}); null when no platform is
     * configured. The frontend needs the id to load those templates.
     */
    public final Integer gtImportPlatformId;

    /**
     * Whether this tenant opted in to the GT authored import templates. Together with a configured
     * {@link #gtImportPlatformId} it decides whether the "use GT platform" choice is offered at the transaction import
     * entry points.
     */
    public final boolean useGtImportTemplates;

    /**
     * Indicates whether at least one GTNet peer is configured to exchange historical price data. Drives the default
     * value of the historical send/receive checkboxes when creating a new Security or Currencypair. False when GTNet is
     * disabled globally.
     */
    public boolean gtNetHasHistoricalExchangePeer;

    /**
     * Indicates whether at least one GTNet peer is configured to exchange intraday (last price) data. Drives the
     * default value of the lastprice send/receive checkboxes when creating a new Security or Currencypair. False when
     * GTNet is disabled globally.
     */
    public boolean gtNetHasLastpriceExchangePeer;

    /**
     * Connector / asset class compatibility enforcement mode (see
     * {@link grafioschtrader.GlobalParamKeyDefault#GLOB_KEY_FORCE_CONNECTOR_MATCH}). The frontend uses this to decide
     * whether to request the pre-filtered connector list (mode 2) or accept the full list (modes 0 and 1).
     */
    public int forceConnectorMatch;

    /**
     * True when the reports estimate the disposal costs of the hypothetical sale (see
     * {@link grafioschtrader.GlobalParamKeyDefault#GLOB_KEY_DISPOSAL_COST_ESTIMATE}). Only then does the tenant dialog
     * offer {@link #tenantDisposalCostEstimate}, and the dealer country input of a trading platform plan is shown only
     * then, or when rule-based trading is enabled.
     */
    public boolean disposalCostEstimate;

    /**
     * Whether this tenant keeps the disposal cost estimate switched on. Together with {@link #disposalCostEstimate} it
     * decides whether the estimate is effective for the tenant, and with it whether the frontend shows the disposal
     * cost columns and the exempt investor input of a security account.
     */
    public boolean tenantDisposalCostEstimate;

    /**
     * True only for the main administrator while the API key of FRED is missing and the reminder is switched on (see
     * {@link grafioschtrader.GlobalParamKeyDefault#GLOB_KEY_FRED_API_KEY_REMINDER}). Without the key the delivered
     * risk-free rates stay empty.
     */
    public boolean fredApiKeyReminder;

    /** Optional sources to review alongside the FRED reminder. The names are also the translation keys. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public List<String> unselectedSectorSources;

    /**
     * Creates a comprehensive GrafioschTrader configuration object.
     *
     * <p>
     * Constructs the complete configuration with all necessary data for the trading application frontend, including
     * entity metadata, field constraints, user preferences, financial precision settings, feature toggles, and
     * tenant-level period locking configuration.
     * </p>
     *
     * @param entityNameWithKeyNameList JPA entity metadata for frontend integration
     * @param fieldSize                 field size constraints from application constants
     * @param uiShowMyProperty          user's UI property display preference
     * @param mostPrivilegedRole        user's highest authorization role
     * @param passwordRegexOk           password policy compliance status
     * @param currencyPrecision         currency-specific decimal precision mapping
     * @param standardPrecision         standard precision constants for field formatting
     * @param useFeatures               set of enabled features for partial functionality control
     * @param tenantClosedUntil         tenant-level date before which transactions are locked
     * @param gtImportPlatformId        the instance's Grafioschtrader import platform, or null when none is configured
     * @param useGtImportTemplates      whether this tenant opted in to the Grafioschtrader import templates
     */
    public ConfigurationWithLoginGT(List<EntityNameWithKeyName> entityNameWithKeyNameList,
        Map<String, Integer> fieldSize, boolean uiShowMyProperty, String mostPrivilegedRole, boolean passwordRegexOk,
        Map<String, Integer> currencyPrecision, Map<String, Integer> standardPrecision,
        Set<? extends FeatureType> useFeatures, LocalDate tenantClosedUntil, Integer gtImportPlatformId,
        boolean useGtImportTemplates) {
      super(entityNameWithKeyNameList, fieldSize, uiShowMyProperty, mostPrivilegedRole, passwordRegexOk,
          standardPrecision);
      this.useFeatures = useFeatures;
      this.currencyPrecision = currencyPrecision;
      this.tenantClosedUntil = tenantClosedUntil;
      this.gtImportPlatformId = gtImportPlatformId;
      this.useGtImportTemplates = useGtImportTemplates;
    }
  }

}
