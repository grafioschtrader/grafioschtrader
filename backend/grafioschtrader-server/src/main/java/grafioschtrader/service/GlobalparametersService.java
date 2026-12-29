package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Currency;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.BaseConstants;
import grafiosch.common.PropertyStringParser;
import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.entities.Globalparameters;
import grafiosch.entities.User;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafiosch.service.EntityLimitService;
import grafioschtrader.GlobalConstants;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.dto.AlgoAlertRetention;
import grafioschtrader.dto.QuoteToleranceRange;
import grafioschtrader.priceupdate.historyquote.HistoryRetryPauses;

/**
 * Service for managing and retrieving global configuration parameters used throughout the GrafioschTrader application.
 *
 * All configuration values are retrieved from the global parameters repository with fallback to predefined default
 * values when specific parameters are not configured. This ensures the application can operate with sensible defaults
 * while allowing administrators to customize behavior through database configuration.
 *
 * The service integrates with Spring Security to access user context for localization and user-specific settings where
 * applicable.
 */
@Service
public class GlobalparametersService {
  /** @return refresh interval in calendar days for funds with holdings */
  public int getSectorRefreshFundHoldingsDays() {
    return boundedInt(GlobalParamKeyDefault.GLOB_KEY_SECTOR_REFRESH_FUND_HOLDINGS_DAYS,
        GlobalParamKeyDefault.MIN_SECTOR_REFRESH_DAYS, GlobalParamKeyDefault.MAX_SECTOR_REFRESH_DAYS,
        GlobalParamKeyDefault.DEFAULT_SECTOR_REFRESH_FUND_HOLDINGS_DAYS);
  }

  /** @return refresh interval in calendar days for other funds and issuer risk products */
  public int getSectorRefreshFundOtherDays() {
    return boundedInt(GlobalParamKeyDefault.GLOB_KEY_SECTOR_REFRESH_FUND_OTHER_DAYS,
        GlobalParamKeyDefault.MIN_SECTOR_REFRESH_DAYS, GlobalParamKeyDefault.MAX_SECTOR_REFRESH_DAYS,
        GlobalParamKeyDefault.DEFAULT_SECTOR_REFRESH_FUND_OTHER_DAYS);
  }

  /** @return refresh interval in calendar days for equity issues */
  public int getSectorRefreshEquityDays() {
    return boundedInt(GlobalParamKeyDefault.GLOB_KEY_SECTOR_REFRESH_EQUITY_DAYS,
        GlobalParamKeyDefault.MIN_SECTOR_REFRESH_DAYS, GlobalParamKeyDefault.MAX_SECTOR_REFRESH_DAYS,
        GlobalParamKeyDefault.DEFAULT_SECTOR_REFRESH_EQUITY_DAYS);
  }

  /** @return date of the last completed full sector load, null before the first one or when the value was cleared */
  public LocalDate getSectorLoadDate() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_SECTOR_LOAD_DATE)
        .map(Globalparameters::getPropertyDate).orElse(null);
  }

  /**
   * Records the completion of a full sector load, as the dividend and split calendars record their last check.
   *
   * @param loadDate UTC day on which the load finished
   */
  public void setSectorLoadDate(LocalDate loadDate) {
    Globalparameters gp = new Globalparameters(GlobalParamKeyDefault.GLOB_KEY_SECTOR_LOAD_DATE);
    gp.setPropertyDate(loadDate);
    gp.setChangedBySystem(true);
    globalparametersJpaRepository.save(gp);
  }

  /** Calendar-day payment delay when a replay dividend has no published payment date. Read once per run. */
  public int getSimulationDividendPaymentDelayDays() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_SIMULATION_DIVIDEND_PAYMENT_DELAY_DAYS)
        .map(Globalparameters::getPropertyInt)
        .filter(value -> value >= GlobalParamKeyDefault.MIN_SIMULATION_DIVIDEND_PAYMENT_DELAY_DAYS
            && value <= GlobalParamKeyDefault.MAX_SIMULATION_DIVIDEND_PAYMENT_DELAY_DAYS)
        .orElse(GlobalParamKeyDefault.DEFAULT_SIMULATION_DIVIDEND_PAYMENT_DELAY_DAYS);
  }

  /**
   * Days after which a resolved value of a user-defined field, or the answer that the source has none, is due again.
   * Read once per fill run; a missing or out of range row falls back to the default.
   *
   * @return the configured days, or {@link GlobalParamKeyDefault#DEFAULT_UDF_FILL_RESOLVER_REFRESH_DAYS}
   */
  public int getUdfFillResolverRefreshDays() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_UDF_FILL_RESOLVER_REFRESH_DAYS)
        .map(Globalparameters::getPropertyInt)
        .filter(value -> value >= GlobalParamKeyDefault.MIN_UDF_FILL_RESOLVER_REFRESH_DAYS
            && value <= GlobalParamKeyDefault.MAX_UDF_FILL_RESOLVER_REFRESH_DAYS)
        .orElse(GlobalParamKeyDefault.DEFAULT_UDF_FILL_RESOLVER_REFRESH_DAYS);
  }

  /** @return the most lines, including the header, a CSV file of a transaction import may have */
  public int getImportCsvMaxLines() {
    return boundedInt(GlobalParamKeyDefault.GLOB_KEY_IMPORT_CSV_MAX_LINES,
        GlobalParamKeyDefault.MIN_IMPORT_CSV_MAX_LINES, GlobalParamKeyDefault.MAX_IMPORT_CSV_MAX_LINES,
        GlobalParamKeyDefault.DEFAULT_IMPORT_CSV_MAX_LINES);
  }

  /**
   * Round trips paid with instance keys per UTC day; 0 disables instance-funded calls only.
   *
   * @return the configured budget, or the default when the row is missing or out of range
   */
  public int getAIDailyRequestsInstance() {
    return boundedInt(GlobalParamKeyDefault.GLOB_KEY_AI_DAILY_REQUESTS_INSTANCE,
        GlobalParamKeyDefault.MIN_AI_DAILY_REQUESTS_INSTANCE, GlobalParamKeyDefault.MAX_AI_DAILY_REQUESTS_INSTANCE,
        GlobalParamKeyDefault.DEFAULT_AI_DAILY_REQUESTS_INSTANCE);
  }

  /**
   * Days the log of the language model requests is kept.
   *
   * @return the configured days, or the default when the row is missing or out of range
   */
  public int getAIRequestLogRetentionDays() {
    return boundedInt(GlobalParamKeyDefault.GLOB_KEY_AI_REQUEST_LOG_RETENTION_DAYS,
        GlobalParamKeyDefault.MIN_AI_REQUEST_LOG_RETENTION_DAYS,
        GlobalParamKeyDefault.MAX_AI_REQUEST_LOG_RETENTION_DAYS,
        GlobalParamKeyDefault.DEFAULT_AI_REQUEST_LOG_RETENTION_DAYS);
  }

  /**
   * Securities one value proposal run of a language model asks for at most.
   *
   * @return the configured number, or the default when the row is missing or out of range
   */
  public int getAISuggestMaxPerRun() {
    return boundedInt(GlobalParamKeyDefault.GLOB_KEY_AI_SUGGEST_MAX_PER_RUN,
        GlobalParamKeyDefault.MIN_AI_SUGGEST_MAX_PER_RUN, GlobalParamKeyDefault.MAX_AI_SUGGEST_MAX_PER_RUN,
        GlobalParamKeyDefault.DEFAULT_AI_SUGGEST_MAX_PER_RUN);
  }

  /**
   * Whether the administrator opened the MCP server ({@code gt.mcp.use}). Read on every request; the entity cache keeps
   * this cheap, and closing the access takes effect at once.
   */
  public boolean isMcpUse() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_MCP_USE)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_MCP_USE) != 0;
  }

  /** Whether the main administrator still wants to be reminded of the missing API key of FRED. */
  public boolean isFredApiKeyReminder() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_FRED_API_KEY_REMINDER)
        .map(Globalparameters::getPropertyInt).orElse(0) != 0;
  }

  /**
   * The language models in order of priority, as the administrator entered them.
   *
   * @return the value of {@code gt.ai.providers}, or null when the row is missing
   */
  public String getAIProviders() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_AI_PROVIDERS)
        .map(Globalparameters::getPropertyString).orElse(null);
  }

  /** Allowed providers, read for each request so withdrawing permission takes effect immediately. */
  public List<String> getAITenantProviders() {
    String value = globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_AI_TENANT_PROVIDERS)
        .map(Globalparameters::getPropertyString).orElse(GlobalParamKeyDefault.DEFAULT_AI_TENANT_PROVIDERS);
    return java.util.Arrays.stream(value.split(",")).map(String::strip)
        .filter(grafioschtrader.udffill.ai.AIChatModelProvider.PROVIDERS::contains).distinct().toList();
  }

  /** Whether rule proposals may fall back to the operator's keys. Value suggestions never do. */
  public boolean isAIInstanceKeysProposeRule() {
    return boundedInt(GlobalParamKeyDefault.GLOB_KEY_AI_INSTANCE_KEYS_PROPOSE_RULE, 0, 1,
        GlobalParamKeyDefault.DEFAULT_AI_INSTANCE_KEYS_PROPOSE_RULE) == 1;
  }

  /** Names of the sources asked for sectors and fund compositions, in upper case, read for each request. */
  public Set<String> getSectorSources() {
    return selectedNames(GlobalParamKeyDefault.GLOB_KEY_SECTOR_SOURCES, GlobalParamKeyDefault.DEFAULT_SECTOR_SOURCES);
  }

  /** Names of the sources whose sector data may be passed on to GTNet peers, in upper case. */
  public Set<String> getSectorGTNetShareSources() {
    return selectedNames(GlobalParamKeyDefault.GLOB_KEY_SECTOR_GTNET_SHARE_SOURCES,
        GlobalParamKeyDefault.DEFAULT_SECTOR_GTNET_SHARE_SOURCES);
  }

  /** @return days after which the composition of a fund counts as outdated */
  public int getSectorMaxAgeDays() {
    return boundedInt(GlobalParamKeyDefault.GLOB_KEY_SECTOR_MAX_AGE_DAYS, GlobalParamKeyDefault.MIN_SECTOR_MAX_AGE_DAYS,
        GlobalParamKeyDefault.MAX_SECTOR_MAX_AGE_DAYS, GlobalParamKeyDefault.DEFAULT_SECTOR_MAX_AGE_DAYS);
  }

  /** Names of the sources of fundamental data, in upper case and in the stored order. */
  public Set<String> getFundamentalSources() {
    return selectedNames(GlobalParamKeyDefault.GLOB_KEY_FUNDAMENTAL_SOURCES,
        GlobalParamKeyDefault.DEFAULT_FUNDAMENTAL_SOURCES);
  }

  /** Only a missing row falls back to the default: a row without a value is the decision to select nothing. */
  private Set<String> selectedNames(String propertyName, String defaultValue) {
    String value = globalparametersJpaRepository.findById(propertyName)
        .map(gp -> Objects.toString(gp.getPropertyString(), "")).orElse(defaultValue);
    return Arrays.stream(value.split(",")).map(String::strip).filter(name -> !name.isEmpty())
        .map(name -> name.toUpperCase(Locale.ROOT)).collect(Collectors.toCollection(LinkedHashSet::new));
  }

  private int boundedInt(String propertyName, int min, int max, int defaultValue) {
    return globalparametersJpaRepository.findById(propertyName).map(Globalparameters::getPropertyInt)
        .filter(value -> value >= min && value <= max).orElse(defaultValue);
  }

  /** Reads the admin setting on each run, with a safe fallback for missing or externally corrupted rows. */
  public int getAlgoAlarmEvaluationIntervalHours() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_ALGO_ALARM_EVALUATION_INTERVAL_HOURS)
        .map(Globalparameters::getPropertyInt).filter(value -> value >= 2 && value <= 6)
        .orElse(GlobalParamKeyDefault.DEFAULT_ALGO_ALARM_EVALUATION_INTERVAL_HOURS);
  }

  /**
   * Retention of the recorded alert notifications. Each limit is checked against its admissible range on its own, so a
   * row written outside the administrator dialog falls back to the default for the offending limit only. The lower
   * bound of the days also keeps the age limit out of the window in which a notification still guards against a
   * repeated alarm.
   *
   * @return the configured limits, or the defaults where a limit is missing or out of range
   * @see GlobalParamKeyDefault#GLOB_KEY_ALGO_ALERT_RETENTION
   */
  public AlgoAlertRetention getAlgoAlertRetention() {
    PropertyStringParser parser = PropertyStringParser
        .parse(globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_ALGO_ALERT_RETENTION)
            .map(Globalparameters::getPropertyString).orElse(null));
    return new AlgoAlertRetention(
        boundedOrDefault(parser.getIntValue(GlobalParamKeyDefault.ALGO_ALERT_RETENTION_DAYS, -1),
            GlobalParamKeyDefault.MIN_ALGO_ALERT_RETENTION_DAYS, GlobalParamKeyDefault.MAX_ALGO_ALERT_RETENTION_DAYS,
            GlobalParamKeyDefault.DEFAULT_ALGO_ALERT_RETENTION_DAYS),
        boundedOrDefault(parser.getIntValue(GlobalParamKeyDefault.ALGO_ALERT_RETENTION_MAX_RECORDS, -1),
            GlobalParamKeyDefault.MIN_ALGO_ALERT_RETENTION_MAX_RECORDS,
            GlobalParamKeyDefault.MAX_ALGO_ALERT_RETENTION_MAX_RECORDS,
            GlobalParamKeyDefault.DEFAULT_ALGO_ALERT_RETENTION_MAX_RECORDS));
  }

  private static int boundedOrDefault(int value, int min, int max, int defaultValue) {
    return value >= min && value <= max ? value : defaultValue;
  }

  /**
   * Longest horizon one historical replay may cover, in trading days.
   *
   * <p>
   * Read on every submit rather than cached, so that raising the ceiling takes effect without a restart. A row outside
   * the bounds the administrator dialog enforces is ignored in favour of the default: the value decides how long a
   * single run may occupy a replay worker, and an externally written row must not be able to block the pool.
   * </p>
   *
   * @return the configured ceiling, or {@link GlobalParamKeyDefault#DEFAULT_SIMULATION_MAX_RUN_TRADING_DAYS}
   * @see GlobalParamKeyDefault#GLOB_KEY_SIMULATION_MAX_RUN_TRADING_DAYS
   */
  public int getSimulationMaxRunTradingDays() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_SIMULATION_MAX_RUN_TRADING_DAYS)
        .map(Globalparameters::getPropertyInt)
        .filter(value -> value >= GlobalParamKeyDefault.MIN_SIMULATION_MAX_RUN_TRADING_DAYS
            && value <= GlobalParamKeyDefault.MAX_SIMULATION_MAX_RUN_TRADING_DAYS)
        .orElse(GlobalParamKeyDefault.DEFAULT_SIMULATION_MAX_RUN_TRADING_DAYS);
  }

  /**
   * How long the simulation run log keeps a row. A row outside the bounds the administrator dialog enforces is ignored
   * in favour of the default, so that an externally written value can neither empty the log nor let it grow unbounded.
   *
   * @return the retention in months, or {@link GlobalParamKeyDefault#DEFAULT_SIMULATION_RUN_LOG_RETENTION_MONTHS}
   */
  public int getSimulationRunLogRetentionMonths() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_SIMULATION_RUN_LOG_RETENTION_MONTHS)
        .map(Globalparameters::getPropertyInt)
        .filter(value -> value >= GlobalParamKeyDefault.MIN_SIMULATION_RUN_LOG_RETENTION_MONTHS
            && value <= GlobalParamKeyDefault.MAX_SIMULATION_RUN_LOG_RETENTION_MONTHS)
        .orElse(GlobalParamKeyDefault.DEFAULT_SIMULATION_RUN_LOG_RETENTION_MONTHS);
  }

  @Autowired
  private EntityLimitService entityLimitService;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private MessageSource messages;

  /**
   * Retrieves currency precision configuration as a map of currency codes to decimal places.
   *
   * Parses the currency precision global parameter which is stored as a comma-separated string of "CURRENCY=PRECISION"
   * pairs (e.g., "USD=2,JPY=0,BTC=8"). If the global parameter is not configured, uses the default precision settings.
   *
   * @return a map where keys are ISO currency codes and values are the number of decimal places to use for that
   *         currency
   * @see GlobalParamKeyDefault#DEFAULT_CURRENCY_PRECISION
   * @see GlobalParamKeyDefault#GLOB_KEY_CURRENCY_PRECISION
   */
  public Map<String, Integer> getCurrencyPrecision() {
    Map<String, Integer> currencyPrecisionMap = new HashMap<>();
    String curPrecision = globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_CURRENCY_PRECISION)
        .map(Globalparameters::getPropertyString).orElse(GlobalParamKeyDefault.DEFAULT_CURRENCY_PRECISION);
    String[] curSinglePre = curPrecision.split(",");
    for (String element : curSinglePre) {
      String[] pair = element.split("=");
      currencyPrecisionMap.put(pair[0], Integer.parseInt(pair[1]));
    }
    return currencyPrecisionMap;
  }

  /**
   * Retrieves the bounds an administrator allows for the per-standing-order quote tolerance.
   *
   * The global parameter is stored as {@code min:max} (for example {@code -3:3}). A negative bound permits a tolerance
   * that reaches into the past first, a positive one into the future first; {@code 0:0} forces every standing order to
   * find its quote exactly on the execution date. A malformed value falls back to the default rather than blocking
   * every save, because the pattern input rule already guards the admin dialog.
   *
   * @return the inclusive lower and upper bound for {@code StandingOrder.quoteToleranceDays}
   * @see GlobalParamKeyDefault#DEFAULT_STANDING_ORDER_QUOTE_TOLERANCE
   * @see GlobalParamKeyDefault#GLOB_KEY_STANDING_ORDER_QUOTE_TOLERANCE
   */
  public QuoteToleranceRange getStandingOrderQuoteToleranceRange() {
    String range = globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_STANDING_ORDER_QUOTE_TOLERANCE)
        .map(Globalparameters::getPropertyString).orElse(GlobalParamKeyDefault.DEFAULT_STANDING_ORDER_QUOTE_TOLERANCE);
    return parseQuoteToleranceRange(range).orElseGet(
        () -> parseQuoteToleranceRange(GlobalParamKeyDefault.DEFAULT_STANDING_ORDER_QUOTE_TOLERANCE).orElseThrow());
  }

  /** Parses a {@code min:max} tolerance range, returning empty when it is malformed or the bounds are inverted. */
  private static Optional<QuoteToleranceRange> parseQuoteToleranceRange(String range) {
    String[] bounds = range == null ? new String[0] : range.split(":");
    if (bounds.length != 2) {
      return Optional.empty();
    }
    try {
      byte min = Byte.parseByte(bounds[0].trim());
      byte max = Byte.parseByte(bounds[1].trim());
      return min <= max ? Optional.of(new QuoteToleranceRange(min, max)) : Optional.empty();
    } catch (NumberFormatException e) {
      return Optional.empty();
    }
  }

  /**
   * Gets the decimal precision for a specific currency.
   *
   * Looks up the precision for the given currency in the currency precision map. If no specific precision is configured
   * for the currency, returns the standard fraction digits default.
   *
   * @param currency the ISO currency code (e.g., "USD", "EUR", "BTC")
   * @return the number of decimal places to use for the specified currency
   * @see #getCurrencyPrecision()
   * @see BaseConstants#FID_STANDARD_FRACTION_DIGITS
   */
  public int getPrecisionForCurrency(String currency) {
    return getCurrencyPrecision().getOrDefault(currency, BaseConstants.FID_STANDARD_FRACTION_DIGITS);
  }

  /**
   * Gets the maximum number of retry attempts for intraday price data updates. This value relates to each individual
   * security.
   *
   * This configuration controls how many times the system will retry fetching intraday price data from external sources
   * before marking the operation as failed.
   *
   * @return the maximum number of intraday retry attempts, defaults to
   *         {@link GlobalParamKeyDefault#DEFAULT_INTRA_RETRY} if not configured
   * @see GlobalParamKeyDefault#GLOB_KEY_INTRA_RETRY
   */
  public short getMaxIntraRetry() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_INTRA_RETRY)
        .map(g -> g.getPropertyInt().shortValue()).orElse(GlobalParamKeyDefault.DEFAULT_INTRA_RETRY);
  }

  /**
   * Gets the retry threshold offset for intraday data observation monitoring.
   *
   * This value is subtracted from the maximum retry count to determine when an instrument should be flagged as
   * potentially non-functioning in monitoring reports. For example, if max retries is 4 and this value is 1,
   * instruments with 3 or 4 retries would be considered problematic.
   *
   * @return the number to subtract from max retry count for monitoring thresholds
   * @see GlobalParamKeyDefault#GLOB_KEY_INTRADAY_OBSERVATION_RETRY_MINUS
   * @see GlobalParamKeyDefault#DEFAULT_INTRADAY_OBSERVATION_RETRY_MINUS
   */
  public int getIntradayObservationRetryMinus() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_INTRADAY_OBSERVATION_RETRY_MINUS)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_INTRADAY_OBSERVATION_RETRY_MINUS);
  }

  /**
   * Gets the percentage threshold for intraday data connector failure alerts.
   *
   * When at least this percentage of instruments using a particular data connector fail to update, the system will
   * generate monitoring alerts. A value of 100% indicates the connector has completely stopped working.
   *
   * @return the percentage threshold (0-100) for connector failure detection
   * @see GlobalParamKeyDefault#GLOB_KEY_INTRADAY_OBSERVATION_FALLING_PERCENTAGE
   * @see GlobalParamKeyDefault#DEFAULT_INTRADAY_OBSERVATION_FALLING_PERCENTAGE
   */
  public int getIntradayObservationFallingPercentage() {
    return globalparametersJpaRepository
        .findById(GlobalParamKeyDefault.GLOB_KEY_INTRADAY_OBSERVATION_FALLING_PERCENTAGE)
        .map(Globalparameters::getPropertyInt)
        .orElse(GlobalParamKeyDefault.DEFAULT_INTRADAY_OBSERVATION_FALLING_PERCENTAGE);
  }

  /**
   * Gets the timeout duration for security and currency intraday update operations.
   *
   * This controls how long the system will wait for intraday price updates to complete before timing out the operation.
   * Longer timeouts allow for more reliable data collection but may delay other system operations.
   *
   * @return the timeout duration in seconds
   * @see GlobalParamKeyDefault#GLOB_KEY_SC_INTRA_UPDATE_TIMEOUT_SECONDS
   * @see GlobalParamKeyDefault#DEFAULT_SC_INTRA_UPDATE_TIMEOUT_SECONDS
   */
  public int getSecurityCurrencyIntradayUpdateTimeout() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_SC_INTRA_UPDATE_TIMEOUT_SECONDS)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_SC_INTRA_UPDATE_TIMEOUT_SECONDS);
  }

  /**
   * Monitoring of historical price data. Transmission error with maximum repetition "gt.history.retry" minus this
   * number. If "gt.history.retry" contains the value 4, this value should be 0 or 1. Thus, an instrument with 4 or 3
   * retries would be considered non-functioning.
   *
   * @return Value that is subtracted from the "gt.history.retry" value.
   */

  public int getHistoryObservationRetryMinus() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_HISTORY_OBSERVATION_RETRY_MINUS)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_HISTORY_OBSERVATION_RETRY_MINUS);
  }

  public int getWatchlistIntradayUpdateTimeout() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_W_INTRA_UPDATE_TIMEOUT_SECONDS)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_W_INTRA_UPDATE_TIMEOUT_SECONDS);
  }

  /**
   * Gets the additional delay in seconds for GTNet last price freshness calculation.
   *
   * This value is combined with the watchlist intraday timeout to calculate the minimum acceptable timestamp for GTNet
   * last price requests. Remote prices older than (current_time - watchlist_timeout - this_delay) will be rejected as
   * stale.
   *
   * @return the delay in seconds, defaults to {@link GlobalParamKeyDefault#DEFAULT_GTNET_LASTPRICE_DELAY_SECONDS}
   * @see GlobalParamKeyDefault#GLOB_KEY_GTNET_LASTPRICE_DELAY_SECONDS
   */
  public int getGTNetLastpriceDelaySeconds() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_GTNET_LASTPRICE_DELAY_SECONDS)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_GTNET_LASTPRICE_DELAY_SECONDS);
  }

  /**
   * Gets the weight of the OHL richness preference used when ranking GTNet historical price suppliers.
   *
   * The stored value is a percentage because global parameters have no floating point column; it is returned as the
   * factor the scoring formula expects, so a stored 50 becomes 0.5 and makes a peer delivering complete open/high/low
   * data score 1.5 times an otherwise identical close-only peer. A stored 0 disables the preference and restores the
   * pure coverage x success rate ordering.
   *
   * @return the weight as a factor, defaults to {@link GlobalParamKeyDefault#DEFAULT_GTNET_OHL_WEIGHT} / 100
   * @see GlobalParamKeyDefault#GLOB_KEY_GTNET_OHL_WEIGHT
   */
  public double getGTNetOhlWeight() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_GTNET_OHL_WEIGHT)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_GTNET_OHL_WEIGHT) / 100.0;
  }

  /**
   * Calculates the minimum acceptable timestamp for GTNet last price requests.
   *
   * The threshold is calculated as: current_time - watchlist_timeout - gtnet_delay. Any price data older than this
   * threshold should be rejected as stale.
   *
   * @return the minimum acceptable timestamp for GTNet prices
   */
  public LocalDateTime getGTNetLastpriceMinAcceptableTimestamp() {
    int totalDelaySeconds = getWatchlistIntradayUpdateTimeout() + getGTNetLastpriceDelaySeconds();
    return LocalDateTime.now().minusSeconds(totalDelaySeconds);
  }

  /**
   * Checks whether GTNet exchange logging is enabled. Delegates to the repository.
   *
   * @return true if GTNet logging is enabled, false otherwise
   */
  public boolean isGNetLogEnabled() {
    return globalparametersJpaRepository.isGNetLogEnabled();
  }

  /**
   * Gets the connector / asset class compatibility enforcement mode. 0 = off, 1 = server-side enforcement, 2 =
   * server-side + frontend dropdown filtering.
   *
   * @return the mode value (0, 1, or 2); defaults to {@link GlobalParamKeyDefault#DEFAULT_FORCE_CONNECTOR_MATCH}
   * @see GlobalParamKeyDefault#GLOB_KEY_FORCE_CONNECTOR_MATCH
   */
  public int getForceConnectorMatch() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_FORCE_CONNECTOR_MATCH)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_FORCE_CONNECTOR_MATCH);
  }

  /**
   * Tells whether the reports estimate the disposal costs of the hypothetical sale of open positions.
   *
   * @return true when {@link GlobalParamKeyDefault#GLOB_KEY_DISPOSAL_COST_ESTIMATE} is set to a value other than 0
   */
  public boolean isDisposalCostEstimate() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_DISPOSAL_COST_ESTIMATE)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_DISPOSAL_COST_ESTIMATE) != 0;
  }

  /**
   * Gets the import platform holding the Grafioschtrader authored import templates. There is no default: an instance
   * whose administrator has not picked a platform does not offer the templates at all.
   *
   * @return the import platform id, or null when no platform is configured for this instance
   * @see GlobalParamKeyDefault#GLOB_KEY_GT_IMPORT_PLATFORM_ID
   */
  public Integer getGtImportPlatformId() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_GT_IMPORT_PLATFORM_ID)
        .map(Globalparameters::getPropertyInt).orElse(null);
  }

  /**
   * Sets or clears the import platform holding the Grafioschtrader authored import templates. Callers are responsible
   * for the administrator check and for verifying that the platform exists.
   *
   * @param idTransactionImportPlatform the platform to use, or null to clear the setting
   */
  @Transactional
  public void setGtImportPlatformId(Integer idTransactionImportPlatform) {
    if (idTransactionImportPlatform == null) {
      globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_GT_IMPORT_PLATFORM_ID)
          .ifPresent(globalparametersJpaRepository::delete);
    } else {
      Globalparameters globalparameters = globalparametersJpaRepository
          .findById(GlobalParamKeyDefault.GLOB_KEY_GT_IMPORT_PLATFORM_ID)
          .orElseGet(() -> new Globalparameters(GlobalParamKeyDefault.GLOB_KEY_GT_IMPORT_PLATFORM_ID));
      globalparametersJpaRepository.save(globalparameters.setPropertyInt(idTransactionImportPlatform));
    }
  }

  /**
   * Gets the maximum number of split entries a user may record per instrument.
   *
   * <p>
   * Resolved for the acting user, so a per-role or per-user override applies. The user comes from the security context
   * rather than a parameter, which keeps the signature and the {@code MaxInstrumentLimits} REST contract unchanged;
   * without an authenticated user the default row of the key applies.
   * </p>
   *
   * @return the configured limit, or {@link Integer#MAX_VALUE} when the key is unconfigured and therefore unlimited
   * @see LimitKeyConfig#KEY_INSTRUMENT_SPLITS
   */
  public int getMaxInstrumentSplits() {
    return entityLimitService.resolveForCurrentUser(LimitKeyConfig.KEY_INSTRUMENT_SPLITS).orElse(Integer.MAX_VALUE);
  }

  /**
   * Gets the maximum number of history-quote periods a user may record per instrument. Resolved for the acting user,
   * see {@link #getMaxInstrumentSplits()}.
   *
   * @return the configured limit, or {@link Integer#MAX_VALUE} when the key is unconfigured and therefore unlimited
   * @see LimitKeyConfig#KEY_INSTRUMENT_HISTORYQUOTE_PERIODS
   */
  public int getMaxInstrumentHistoryquotePeriods() {
    return entityLimitService.resolveForCurrentUser(LimitKeyConfig.KEY_INSTRUMENT_HISTORYQUOTE_PERIODS)
        .orElse(Integer.MAX_VALUE);
  }

  /**
   * Gets the timestamp when GTNetExchange was last synchronized with peers.
   *
   * The timestamp is stored as a Date in the global parameters. If the parameter is not configured or has never been
   * set, returns the epoch (1970-01-01) indicating no sync has occurred.
   *
   * @return the last sync timestamp, or epoch (0L) if never synced
   * @see GlobalParamKeyDefault#GLOB_KEY_GTNET_EXCHANGE_SYNC_TIMESTAMP
   */
  public LocalDateTime getGTNetExchangeSyncTimestamp() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_GTNET_EXCHANGE_SYNC_TIMESTAMP)
        .map(Globalparameters::getPropertyDateTime).orElse(GlobalParamKeyDefault.DEFAULT_GTNET_EXCHANGE_SYNC_TIMESTAMP);
  }

  /**
   * Updates the GTNet exchange sync timestamp to the current time.
   *
   * Called after a successful GTNet exchange synchronization job to record when the last sync occurred. This timestamp
   * is used to determine which GTNetExchange entries have changed since the last sync.
   *
   * @return the saved Globalparameters entity
   * @see GlobalParamKeyDefault#GLOB_KEY_GTNET_EXCHANGE_SYNC_TIMESTAMP
   */
  public Globalparameters updateGTNetExchangeSyncTimestamp() {
    Globalparameters gp = globalparametersJpaRepository
        .findById(GlobalParamKeyDefault.GLOB_KEY_GTNET_EXCHANGE_SYNC_TIMESTAMP)
        .orElse(new Globalparameters(GlobalParamKeyDefault.GLOB_KEY_GTNET_EXCHANGE_SYNC_TIMESTAMP));
    gp.setPropertyDateTime(java.time.LocalDateTime.now());
    gp.setChangedBySystem(true);
    return globalparametersJpaRepository.save(gp);
  }

  /**
   * Retrieves a global parameter entity by its property name.
   *
   * This is a generic method for accessing any global parameter directly. Most callers should use the specific typed
   * methods provided by this service rather than this generic accessor.
   *
   * @param property the property name/key to look up
   * @return an Optional containing the global parameter if found, empty otherwise
   */
  public Optional<Globalparameters> getGlobalparametersByProperty(String property) {
    return globalparametersJpaRepository.findById(property);
  }

  /**
   * Gets the maximum number of retry attempts for dividend data updates. This value relates to each individual
   * security.
   *
   * Controls how many times the system will attempt to fetch dividend information from external sources before giving
   * up.
   *
   * @return the maximum number of dividend retry attempts
   * @see GlobalParamKeyDefault#GLOB_KEY_DIVIDEND_RETRY
   * @see GlobalParamKeyDefault#DEFAULT_DIVIDEND_RETRY
   */
  public short getMaxDividendRetry() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_DIVIDEND_RETRY)
        .map(g -> g.getPropertyInt().shortValue()).orElse(GlobalParamKeyDefault.DEFAULT_DIVIDEND_RETRY);
  }

  /**
   * Gets the maximum number of retry attempts for stock split data updates. This value relates to each individual
   * security.
   *
   *
   * Controls retry behavior when fetching stock split information from external data sources.
   *
   * @return the maximum number of stock split retry attempts
   * @see GlobalParamKeyDefault#GLOB_KEY_SPLIT_RETRY
   * @see GlobalParamKeyDefault#DEFAULT_SPLIT_RETRY
   */
  public short getMaxSplitRetry() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_SPLIT_RETRY)
        .map(g -> g.getPropertyInt().shortValue()).orElse(GlobalParamKeyDefault.DEFAULT_SPLIT_RETRY);
  }

  /**
   * Gets the number of calendar days without a price delivered by the history connector after which the prices of an
   * instrument count as out of date and the instrument is reported as defective.
   *
   * @return the number of days; 0 switches this cause of a defect off
   * @see GlobalParamKeyDefault#GLOB_KEY_DEFECT_STALE_DAYS
   * @see GlobalParamKeyDefault#DEFAULT_DEFECT_STALE_DAYS
   */
  public int getDefectStaleDays() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_DEFECT_STALE_DAYS)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_DEFECT_STALE_DAYS);
  }

  /**
   * Whether the current notices of Nasdaq about reverse splits are read every day.
   *
   * @return true when the operator has switched it on
   * @see GlobalParamKeyDefault#GLOB_KEY_NASDAQ_NOTICES
   */
  public boolean isNasdaqNoticesUsed() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_NASDAQ_NOTICES)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_NASDAQ_NOTICES) != 0;
  }

  /**
   * Gets the historical price update strategy configuration.
   *
   *
   * Determines whether historical price updates are performed:
   * <ul>
   * <li>0: Once per day regardless of stock exchange</li>
   * <li>1: According to individual stock exchange closing times</li>
   * </ul>
   *
   *
   * Using stock exchange-specific timing can provide more timely updates but requires more complex scheduling logic.
   *
   * @return 0 for daily updates, 1 for exchange-specific timing
   * @see GlobalParamKeyDefault#GLOB_KEY_UPDATE_PRICE_BY_EXCHANGE
   * @see GlobalParamKeyDefault#DEFAULT_UPDATE_PRICE_BY_EXCHANGE
   */
  public int getUpdatePriceByStockexchange() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_UPDATE_PRICE_BY_EXCHANGE)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_UPDATE_PRICE_BY_EXCHANGE);
  }

  /**
   * Gets the lookback period for historical price data monitoring.
   *
   *
   * Instruments are only included in monitoring calculations if they have had a successful data transfer within this
   * many days from the current date. This prevents inactive or delisted instruments from skewing monitoring statistics
   * and alerts.
   *
   * @return the number of days to look back for successful transfers
   * @see GlobalParamKeyDefault#GLOB_KEY_HISTORY_OBSERVATION_DAYS_BACK
   * @see GlobalParamKeyDefault#DEFAULT_HISTORY_OBSERVATION_DAYS_BACK
   */
  public int getHistoryObservationDaysBack() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_HISTORY_OBSERVATION_DAYS_BACK)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_HISTORY_OBSERVATION_DAYS_BACK);
  }

  /**
   * Gets the configured start date for data feed operations.
   *
   *
   * This represents the earliest date from which the system will attempt to collect historical data. Data before this
   * date is not processed to avoid unnecessary historical data collection and to maintain reasonable system
   * performance.
   *
   * @return the start date for data feed operations
   */
  public LocalDate getStartFeedDate() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_START_FEED_DATE)
        .map(Globalparameters::getPropertyDate).orElse(GlobalParamKeyDefault.DEFAULT_START_FEED_DATE);
  }

  /**
   * Gets the alternative lookback period for intraday observation monitoring.
   *
   *
   * This provides an alternative time window for intraday monitoring when the primary observation criteria are not met.
   * It allows for more flexible monitoring strategies depending on market conditions and data availability.
   *
   * @return the alternative lookback period in days for intraday monitoring
   * @see GlobalParamKeyDefault#GLOB_KEY_INTRADAY_OBSERVATION_OR_DAYS_BACK
   * @see GlobalParamKeyDefault#DEFAULT_INTRADAY_OBSERVATION_OR_DAYS_BACK
   */
  public int getIntradayObservationOrDaysBack() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_INTRADAY_OBSERVATION_OR_DAYS_BACK)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_INTRADAY_OBSERVATION_OR_DAYS_BACK);
  }

  /**
   * Gets the maximum number of days for currency exchange rate gap filling.
   *
   *
   * When historical currency exchange rate data has gaps, the system will attempt to fill missing values by
   * interpolation or using the last known rate. This parameter limits how large a gap can be filled to ensure data
   * quality and prevent propagation of stale rates.
   *
   * @return the maximum number of days for currency rate gap filling
   * @see GlobalParamKeyDefault#GLOB_KEY_HISTORY_MAX_FILLDAYS_CURRENCY
   * @see GlobalParamKeyDefault#DEFAULT_HISTORY_MAX_FILLDAYS_CURRENCY
   */
  public int getMaxFillDaysCurrency() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_HISTORY_MAX_FILLDAYS_CURRENCY)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyDefault.DEFAULT_HISTORY_MAX_FILLDAYS_CURRENCY);
  }

  /**
   * Gets the maximum number of retry attempts for historical price data updates.
   *
   *
   * This configuration controls how many times the system will retry fetching historical price data from external
   * sources before marking the operation as failed.
   *
   * @return the maximum number of historical data retry attempts
   * @see GlobalParamKeyDefault#GLOB_KEY_HISTORY_RETRY
   * @see GlobalParamKeyDefault#DEFAULT_HISTORY_RETRY
   */
  public short getMaxHistoryRetry() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_HISTORY_RETRY)
        .map(g -> g.getPropertyInt().shortValue()).orElse(GlobalParamKeyDefault.DEFAULT_HISTORY_RETRY);
  }

  /**
   * Gets the pauses after which an instrument that has reached {@code gt.history.retry} is requested again.
   *
   * @return the pauses in days, without any entry when further attempts are switched off; a malformed value gives the
   *         default
   * @see GlobalParamKeyDefault#GLOB_KEY_HISTORY_RETRY_PAUSES
   * @see GlobalParamKeyDefault#DEFAULT_HISTORY_RETRY_PAUSES
   */
  public HistoryRetryPauses getHistoryRetryPauses() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_HISTORY_RETRY_PAUSES)
        .map(Globalparameters::getPropertyString).flatMap(HistoryRetryPauses::parse)
        .orElseGet(() -> HistoryRetryPauses.parse(GlobalParamKeyDefault.DEFAULT_HISTORY_RETRY_PAUSES).orElseThrow());
  }

  /**
   * Gets the additional GTNet retry budget that applies once the connector retry cap has been reached. The
   * per-instrument counter (retry_history_load / retry_intra_load) keeps climbing through this band on GTNet failures
   * and is capped down to the connector cap on GTNet successes.
   *
   * @return the GTNet-only fallback retry budget; defaults to {@link GlobalParamKeyDefault#DEFAULT_GTNET_QUOTE_RETRY}
   * @see GlobalParamKeyDefault#GLOB_KEY_GTNET_QUOTE_RETRY
   */
  public short getGTNetQuoteRetry() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_GTNET_QUOTE_RETRY)
        .map(g -> g.getPropertyInt().shortValue()).orElse(GlobalParamKeyDefault.DEFAULT_GTNET_QUOTE_RETRY);
  }

  /**
   * Gets the percentage threshold for historical data connector failure alerts.
   *
   *
   * When at least this percentage of instruments using a particular historical data connector fail to update, the
   * system will generate monitoring alerts. A value of 100% indicates the connector has completely stopped working for
   * historical data retrieval.
   *
   * @return the percentage threshold (0-100) for historical connector failure detection
   * @see GlobalParamKeyDefault#GLOB_KEY_HISTORY_OBSERVATION_FALLING_PERCENTAGE
   * @see GlobalParamKeyDefault#DEFAULT_HISTORY_OBSERVATION_FALLING_PERCENTAGE
   */
  public int getHistoryObservationFallingPercentage() {
    return globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_HISTORY_OBSERVATION_FALLING_PERCENTAGE)
        .map(Globalparameters::getPropertyInt)
        .orElse(GlobalParamKeyDefault.DEFAULT_HISTORY_OBSERVATION_FALLING_PERCENTAGE);
  }

  /**
   * Gets a list of all available currencies formatted for HTML select elements.
   *
   *
   * This method combines standard ISO currencies with supported cryptocurrencies to provide a comprehensive list for
   * user interface elements. The list includes:
   * <ul>
   * <li>All available ISO 4217 currency codes, sorted alphabetically</li>
   * <li>Supported cryptocurrencies with localized labels indicating their crypto status</li>
   * </ul>
   *
   *
   * The cryptocurrency labels are localized using the current user's locale and message source configuration.
   *
   * @return a list of currency options suitable for HTML select elements, where each option contains the currency code
   *         as both key and initial value, with cryptocurrencies having descriptive labels
   * @see GlobalConstants#CRYPTO_CURRENCY_SUPPORTED
   * @see ValueKeyHtmlSelectOptions
   */
  /**
   * Gets the GTNet entry ID of this server instance.
   *
   * @return the own GTNet ID, or null if not configured
   */
  public Integer getGNetMyEntryID() {
    return globalparametersJpaRepository.getGNetMyEntryID();
  }

  public List<ValueKeyHtmlSelectOptions> getCurrencies() {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    final List<ValueKeyHtmlSelectOptions> currencies = Currency.getAvailableCurrencies().stream()
        .sorted((currency1, currency2) -> currency1.getCurrencyCode().compareTo(currency2.getCurrencyCode()))
        .map(currency -> new ValueKeyHtmlSelectOptions(currency.getCurrencyCode(), currency.getCurrencyCode()))
        .collect(Collectors.toList());
    // Add crypto currency
    GlobalConstants.CRYPTO_CURRENCY_SUPPORTED.forEach(cc -> currencies.add(new ValueKeyHtmlSelectOptions(cc,
        cc + "(" + messages.getMessage("cryptocurrency", null, user.createAndGetJavaLocale()) + ")")));

    return currencies;
  }

}
