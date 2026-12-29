package grafioschtrader;

import java.time.LocalDate;
import java.time.LocalDateTime;

import grafiosch.GlobalParamKeyBaseDefault;

/**
 * GrafioschTrader-specific global parameter keys and default values extending base configuration.
 *
 * <p>
 * This class defines trading platform-specific configuration parameters including connector settings, data feed
 * configurations, market data processing parameters, tenant limits, and trading-related constraints. It extends the
 * base global parameters with domain-specific settings for financial data management, price updates, and trading
 * platform operations.
 * </p>
 */
public class GlobalParamKeyDefault extends GlobalParamKeyBaseDefault {
  /**
   * Opens the MCP server for AI assistants: 1 lets users create access tokens and connect assistants, 0 refuses every
   * token at once. Requires the deployment switch {@code gt.use.mcp}, which only decides whether the code is loaded.
   */
  public static final String GLOB_KEY_MCP_USE = GlobalConstants.GT_PREFIX + "mcp.use";
  public static final int DEFAULT_MCP_USE = 0;

  /**
   * Whether the main administrator is reminded after signing in that the API key of FRED is missing (0 = off, 1 = on).
   * The message itself offers to switch it off. A missing row means no reminder.
   */
  public static final String GLOB_KEY_FRED_API_KEY_REMINDER = GlobalConstants.GT_PREFIX + "fred.apikey.reminder";

  /**
   * Days after which a value of a user-defined field with the fill source RESOLVER, or the answer that the source has
   * none, is looked up again.
   */
  public static final String GLOB_KEY_UDF_FILL_RESOLVER_REFRESH_DAYS = GlobalConstants.GT_PREFIX
      + "udf.fill.resolver.refresh.days";
  public static final int DEFAULT_UDF_FILL_RESOLVER_REFRESH_DAYS = 30;
  public static final int MIN_UDF_FILL_RESOLVER_REFRESH_DAYS = 1;
  public static final int MAX_UDF_FILL_RESOLVER_REFRESH_DAYS = 365;

  /** Calendar days between sector refreshes, bounded by the input rule of the three global parameters. */
  public static final int MIN_SECTOR_REFRESH_DAYS = 1;
  public static final int MAX_SECTOR_REFRESH_DAYS = 3650;
  public static final String GLOB_KEY_SECTOR_REFRESH_FUND_HOLDINGS_DAYS = GlobalConstants.GT_PREFIX
      + "sector.refresh.fund.holdings.days";
  public static final int DEFAULT_SECTOR_REFRESH_FUND_HOLDINGS_DAYS = 7;
  public static final String GLOB_KEY_SECTOR_REFRESH_FUND_OTHER_DAYS = GlobalConstants.GT_PREFIX
      + "sector.refresh.fund.other.days";
  public static final int DEFAULT_SECTOR_REFRESH_FUND_OTHER_DAYS = 30;
  public static final String GLOB_KEY_SECTOR_REFRESH_EQUITY_DAYS = GlobalConstants.GT_PREFIX
      + "sector.refresh.equity.days";
  public static final int DEFAULT_SECTOR_REFRESH_EQUITY_DAYS = 180;
  /**
   * Date of the last completed sector load of all securities, written by the system. A full load also reloads every
   * profile and equity classification obtained after this date, so resetting it to an earlier day repeats the work done
   * since then.
   */
  public static final String GLOB_KEY_SECTOR_LOAD_DATE = GlobalConstants.GT_PREFIX + "sector.load.date";

  /**
   * Sources asked for sectors and fund compositions, comma-separated. Empty disables every provider request. The
   * default leaves out L&G, whose pages are requested with the profile of a financial adviser in Switzerland, which
   * only the administrator can confirm.
   */
  public static final String GLOB_KEY_SECTOR_SOURCES = GlobalConstants.GT_PREFIX + "sector.sources";
  public static final String DEFAULT_SECTOR_SOURCES = "derived,findb,yahoo,ishares,xtrackers,spdr,"
      + "invesco,vaneck,amundi,six";

  /**
   * Sources whose sector data this installation passes on to GTNet peers with an agreement for SECTOR_DATA. Yahoo and
   * Eulerpool are bound to the terms of the provider or a personal key; manual entries and uploaded holdings files are
   * decisions and files of users. None of them is part of the default.
   */
  public static final String GLOB_KEY_SECTOR_GTNET_SHARE_SOURCES = GlobalConstants.GT_PREFIX
      + "sector.gtnet.share.sources";
  public static final String DEFAULT_SECTOR_GTNET_SHARE_SOURCES = "ishares,xtrackers,spdr,invesco,vaneck,amundi,landg,findb";

  /** Days after which the composition of a fund counts as outdated. */
  public static final String GLOB_KEY_SECTOR_MAX_AGE_DAYS = GlobalConstants.GT_PREFIX + "sector.max.age.days";
  public static final int DEFAULT_SECTOR_MAX_AGE_DAYS = 120;
  public static final int MIN_SECTOR_MAX_AGE_DAYS = 1;
  public static final int MAX_SECTOR_MAX_AGE_DAYS = 3650;

  /**
   * Sources of fundamental data, comma-separated. Finnhub and Eulerpool also need their connector API key. Empty
   * disables every fundamental request, scheduled or manual.
   */
  public static final String GLOB_KEY_FUNDAMENTAL_SOURCES = GlobalConstants.GT_PREFIX + "fundamental.sources";
  public static final String DEFAULT_FUNDAMENTAL_SOURCES = "sec,yahoo,finnhub,eulerpool";

  /**
   * Language models in order of priority, comma-separated, each optionally with a model, for example
   * {@code gemini:gemini-3.8-flash,openai}. The value {@code none} switches every model feature off.
   */
  public static final String GLOB_KEY_AI_PROVIDERS = GlobalConstants.GT_PREFIX + "ai.providers";
  public static final String GLOB_KEY_AI_TENANT_PROVIDERS = GlobalConstants.GT_PREFIX + "ai.tenant.providers";
  public static final String DEFAULT_AI_TENANT_PROVIDERS = "anthropic,openai,gemini";
  public static final String GLOB_KEY_AI_INSTANCE_KEYS_PROPOSE_RULE = GlobalConstants.GT_PREFIX
      + "ai.instance.keys.propose.rule";
  public static final int DEFAULT_AI_INSTANCE_KEYS_PROPOSE_RULE = 0;

  /** Round trips to a language model per UTC day for the whole instance; 0 disables every model call. */
  public static final String GLOB_KEY_AI_DAILY_REQUESTS_INSTANCE = GlobalConstants.GT_PREFIX
      + "ai.daily.requests.instance";
  public static final int DEFAULT_AI_DAILY_REQUESTS_INSTANCE = 1000;
  public static final int MIN_AI_DAILY_REQUESTS_INSTANCE = 0;
  public static final int MAX_AI_DAILY_REQUESTS_INSTANCE = 100000;

  /** Days the log of the language model requests is kept. */
  public static final String GLOB_KEY_AI_REQUEST_LOG_RETENTION_DAYS = GlobalConstants.GT_PREFIX
      + "ai.request.log.retention.days";
  public static final int DEFAULT_AI_REQUEST_LOG_RETENTION_DAYS = 90;
  public static final int MIN_AI_REQUEST_LOG_RETENTION_DAYS = 2;
  public static final int MAX_AI_REQUEST_LOG_RETENTION_DAYS = 3650;

  /** Securities one value proposal run of a language model asks for at most. */
  public static final String GLOB_KEY_AI_SUGGEST_MAX_PER_RUN = GlobalConstants.GT_PREFIX + "ai.suggest.max.per.run";
  public static final int DEFAULT_AI_SUGGEST_MAX_PER_RUN = 50;
  public static final int MIN_AI_SUGGEST_MAX_PER_RUN = 1;
  public static final int MAX_AI_SUGGEST_MAX_PER_RUN = 500;

  /** Calendar-day fallback for replay dividends without a payment date. */
  public static final String GLOB_KEY_SIMULATION_DIVIDEND_PAYMENT_DELAY_DAYS = GlobalConstants.GT_PREFIX
      + "simulation.dividend.payment.delay.days";
  public static final int DEFAULT_SIMULATION_DIVIDEND_PAYMENT_DELAY_DAYS = 16;
  public static final int MIN_SIMULATION_DIVIDEND_PAYMENT_DELAY_DAYS = 1;
  public static final int MAX_SIMULATION_DIVIDEND_PAYMENT_DELAY_DAYS = 32;

  /** Background fallback interval for rule based alerts, in whole hours. */
  public static final String GLOB_KEY_ALGO_ALARM_EVALUATION_INTERVAL_HOURS = "gt.algo.alarm.evaluation.interval.hours";
  public static final int DEFAULT_ALGO_ALARM_EVALUATION_INTERVAL_HOURS = 4;

  /**
   * Retention of the recorded alert notifications per tenant, in the form {@code Days=180,MaxRecords=200}. A
   * notification is removed as soon as it exceeds either limit, provided it has finished its delivery and is older than
   * {@link #ALGO_ALERT_PROTECTED_DAYS}.
   */
  public static final String GLOB_KEY_ALGO_ALERT_RETENTION = GlobalConstants.GT_PREFIX + "algo.alert.retention";
  public static final String ALGO_ALERT_RETENTION_DAYS = "Days";
  public static final String ALGO_ALERT_RETENTION_MAX_RECORDS = "MaxRecords";
  public static final int DEFAULT_ALGO_ALERT_RETENTION_DAYS = 180;
  public static final int MIN_ALGO_ALERT_RETENTION_DAYS = 10;
  public static final int MAX_ALGO_ALERT_RETENTION_DAYS = 999;
  public static final int DEFAULT_ALGO_ALERT_RETENTION_MAX_RECORDS = 200;
  public static final int MIN_ALGO_ALERT_RETENTION_MAX_RECORDS = 20;
  public static final int MAX_ALGO_ALERT_RETENTION_MAX_RECORDS = 2000;

  /**
   * Days during which a recorded notification can neither be deleted by the user nor by the retention: its row is the
   * only guard against the same alarm being sent again. A level triggered alert is evaluated several times a day, and a
   * mean reversion signal is keyed by its valuation date, which stays the same over weekends, holidays and stale
   * prices. Equal to the smallest retention in days, so the age limit never reaches into the window.
   */
  public static final int ALGO_ALERT_PROTECTED_DAYS = MIN_ALGO_ALERT_RETENTION_DAYS;

  /**
   * Longest horizon a single historical replay may cover, counted in trading days rather than calendar days. The
   * ceiling protects the replay worker pool: one run occupies a worker for its whole horizon, so an unbounded one
   * starves every other replay of the instance. An administrator raises or lowers it according to how much hardware the
   * instance has and how many clients share it.
   */
  public static final String GLOB_KEY_SIMULATION_MAX_RUN_TRADING_DAYS = GlobalConstants.GT_PREFIX
      + "simulation.max.run.trading.days";
  /** Roughly twelve years of trading days. */
  public static final int DEFAULT_SIMULATION_MAX_RUN_TRADING_DAYS = 3000;
  /** Smallest horizon an administrator may configure, a bit over one trading year. */
  public static final int MIN_SIMULATION_MAX_RUN_TRADING_DAYS = 300;
  /** Largest horizon an administrator may configure, roughly thirty years of trading days. */
  public static final int MAX_SIMULATION_MAX_RUN_TRADING_DAYS = 7500;

  /**
   * Months a row of the simulation run log is kept. The log is the data basis for a run budget, so it should span
   * enough runs and software versions; older rows are deleted whenever a new one is written.
   */
  public static final String GLOB_KEY_SIMULATION_RUN_LOG_RETENTION_MONTHS = GlobalConstants.GT_PREFIX
      + "simulation.run.log.retention.months";
  public static final int DEFAULT_SIMULATION_RUN_LOG_RETENTION_MONTHS = 36;
  public static final int MIN_SIMULATION_RUN_LOG_RETENTION_MONTHS = 1;
  public static final int MAX_SIMULATION_RUN_LOG_RETENTION_MONTHS = 120;

  /** Default currency precision configuration. */
  public static final String DEFAULT_CURRENCY_PRECISION = "BTC=8,ETH=7,JPY=0,ZAR=0";

  /** Default number of retry attempts for intraday price updates. */
  public static final short DEFAULT_INTRA_RETRY = 4;

  /** Default number of retry attempts for historical price updates. */
  public static final short DEFAULT_HISTORY_RETRY = 4;

  /** Default pauses in days before an instrument that has reached gt.history.retry is requested again. */
  public static final String DEFAULT_HISTORY_RETRY_PAUSES = "6,12,20";

  /**
   * Default number of additional GTNet retry attempts allowed once the connector retry counter has reached its cap
   * (gt.history.retry / gt.intra.retry). Acts as the GTNet-only fallback budget; a single value applies to both
   * historical and intraday flows.
   */
  public static final short DEFAULT_GTNET_QUOTE_RETRY = 8;

  /**
   * Default weight of the OHL richness preference when ranking GTNet historical price suppliers, expressed in percent.
   * 50 means a peer reporting 100% complete open/high/low data scores 1.5 times a peer reporting none of it, while
   * instrument coverage and reliability remain the dominant factors. 0 disables the preference.
   */
  public static final int DEFAULT_GTNET_OHL_WEIGHT = 50;

  /** Default number of retry attempts for dividend data updates. */
  public static final short DEFAULT_DIVIDEND_RETRY = 2;

  /** Default number of retry attempts for stock split data updates. */
  public static final short DEFAULT_SPLIT_RETRY = 2;

  /** Default number of calendar days without a delivered historical price after which prices count as out of date. */
  public static final int DEFAULT_DEFECT_STALE_DAYS = 30;

  /** The notices of Nasdaq are not read by default, because its terms allow a non-commercial use only. */
  public static final int DEFAULT_NASDAQ_NOTICES = 0;

  /** Default timeout in seconds for security intraday update operations. */
  public static final int DEFAULT_SC_INTRA_UPDATE_TIMEOUT_SECONDS = 300;
  public static final int DEFAULT_W_INTRA_UPDATE_TIMEOUT_SECONDS = 1200;
  /** Default additional delay in seconds for GTNet lastprice freshness calculation. */
  public static final int DEFAULT_GTNET_LASTPRICE_DELAY_SECONDS = 300;
  public static final int DEFUALT_MAX_WATCHLIST = 30;
  public static final LocalDate DEFAULT_START_FEED_DATE = LocalDate.of(2000, 1, 1);
  public static final int DEFAULT_INTRADAY_OBSERVATION_OR_DAYS_BACK = 60;
  public static final int DEFAULT_INTRADAY_OBSERVATION_RETRY_MINUS = 0;
  public static final int DEFAULT_INTRADAY_OBSERVATION_FALLING_PERCENTAGE = 80;
  public static final int DEFAULT_HISTORY_OBSERVATION_DAYS_BACK = 60;
  public static final int DEFAULT_HISTORY_OBSERVATION_RETRY_MINUS = 0;
  public static final int DEFAULT_HISTORY_OBSERVATION_FALLING_PERCENTAGE = 80;
  public static final int DEFAULT_HISTORY_MAX_FILLDAYS_CURRENCY = 5;
  public static final int DEFAULT_UPDATE_PRICE_BY_EXCHANGE = 0;

  /** Default mode for connector / asset class compatibility enforcement (0=off, 1=server only, 2=server + UI). */
  public static final int DEFAULT_FORCE_CONNECTOR_MATCH = 0;

  /** Default of the disposal cost estimate switch: off, the reports value positions by a free hypothetical sale. */
  public static final int DEFAULT_DISPOSAL_COST_ESTIMATE = 0;

  /** Default maximum number of split entries a user may record per instrument. */
  public static final int DEFAULT_MAX_INSTRUMENT_SPLITS = 20;
  /** Default maximum number of history-quote periods a user may record per instrument. */
  public static final int DEFAULT_MAX_INSTRUMENT_HISTORYQUOTE_PERIODS = 20;

  /**
   * Default bounds, written as {@code min:max}, for the per-standing-order quote tolerance. The tolerance says how far
   * the price or exchange rate may deviate from the execution date; the default leaves both directions open, while
   * {@code 0:3} would forbid reaching into the past and {@code 0:0} would enforce exact dates.
   */
  public static final String DEFAULT_STANDING_ORDER_QUOTE_TOLERANCE = "-3:3";

  public static final String GLOB_KEY_CURRENCY_PRECISION = GlobalConstants.GT_PREFIX + "currency.precision";
  public static final String GLOB_KEY_STANDING_ORDER_QUOTE_TOLERANCE = GlobalConstants.GT_PREFIX
      + "standing.order.quote.tolerance";
  /** Connector settings */
  public static final String GLOB_KEY_CRYPTOCURRENCY_HISTORY_CONNECTOR = GlobalConstants.GT_PREFIX
      + "cryptocurrency.history.connector";
  public static final String GLOB_KEY_CRYPTOCURRENCY_INTRA_CONNECTOR = GlobalConstants.GT_PREFIX
      + "cryptocurrency.intra.connector";
  public static final String GLOB_KEY_CURRENCY_HISTORY_CONNECTOR = GlobalConstants.GT_PREFIX
      + "currency.history.connector";
  public static final String GLOB_KEY_CURRENCY_INTRA_CONNECTOR = GlobalConstants.GT_PREFIX + "currency.intra.connector";
  public static final String GLOB_KEY_INTRA_RETRY = GlobalConstants.GT_PREFIX + "intra.retry";
  public static final String GLOB_KEY_HISTORY_RETRY = GlobalConstants.GT_PREFIX + "history.retry";
  /**
   * Comma-separated pauses in days. An instrument that has reached gt.history.retry is requested once after each pause.
   * After the last one it is left alone. The value 0 switches these attempts off.
   */
  public static final String GLOB_KEY_HISTORY_RETRY_PAUSES = GlobalConstants.GT_PREFIX + "history.retry.pauses";
  /**
   * Number of additional retry attempts allowed via GTNet after the connector retry cap is reached. Counter resumes
   * climbing past gt.history.retry / gt.intra.retry only via GTNet failures.
   */
  public static final String GLOB_KEY_GTNET_QUOTE_RETRY = GlobalConstants.GT_PREFIX + "gtnet.quote.retry";
  public static final String GLOB_KEY_DIVIDEND_RETRY = GlobalConstants.GT_PREFIX + "dividend.retry";
  public static final String GLOB_KEY_SPLIT_RETRY = GlobalConstants.GT_PREFIX + "split.retry";
  /** Days without a price delivered by the history connector until an instrument defect is reported; 0 switches off. */
  public static final String GLOB_KEY_DEFECT_STALE_DAYS = GlobalConstants.GT_PREFIX + "defect.stale.days";
  /** Whether the notices of Nasdaq about reverse splits are read every day: 1 yes, 0 no. */
  public static final String GLOB_KEY_NASDAQ_NOTICES = GlobalConstants.GT_PREFIX + "security.action.nasdaq.notices";
  public static final String GLOB_KEY_START_FEED_DATE = GlobalConstants.GT_PREFIX + "core.data.feed.start.date";
  public static final String GLOB_KEY_SC_INTRA_UPDATE_TIMEOUT_SECONDS = GlobalConstants.GT_PREFIX
      + "sc.intra.update.timeout.seconds";
  public static final String GLOB_KEY_W_INTRA_UPDATE_TIMEOUT_SECONDS = GlobalConstants.GT_PREFIX
      + "w.intra.update.timeout.seconds";
  /** Additional delay in seconds for GTNet lastprice freshness threshold calculation. */
  public static final String GLOB_KEY_GTNET_LASTPRICE_DELAY_SECONDS = GlobalConstants.GT_PREFIX
      + "gtnet.lastprice.delay.seconds";
  /**
   * Weight in percent of the OHL richness preference used when ranking GTNet historical price suppliers. Applies to
   * securities only; currency pairs never report an OHL percentage and are therefore ranked without this factor.
   */
  public static final String GLOB_KEY_GTNET_OHL_WEIGHT = GlobalConstants.GT_PREFIX + "gtnet.ohl.weight";
  public static final String GLOB_KEY_HISTORY_MAX_FILLDAYS_CURRENCY = GlobalConstants.GT_PREFIX
      + "history.max.filldays.currency";
  public static final String GLOB_KEY_INTRADAY_OBSERVATION_OR_DAYS_BACK = GlobalConstants.GT_PREFIX
      + "intraday.observation.or.days.back";
  public static final String GLOB_KEY_INTRADAY_OBSERVATION_RETRY_MINUS = GlobalConstants.GT_PREFIX
      + "intraday.observation.retry.minus";
  public static final String GLOB_KEY_INTRADAY_OBSERVATION_FALLING_PERCENTAGE = GlobalConstants.GT_PREFIX
      + "intraday.observation.falling.percentage";
  public static final String GLOB_KEY_HISTORY_OBSERVATION_DAYS_BACK = GlobalConstants.GT_PREFIX
      + "history.observation.days.back";
  public static final String GLOB_KEY_HISTORY_OBSERVATION_RETRY_MINUS = GlobalConstants.GT_PREFIX
      + "history.observation.retry.minus";
  public static final String GLOB_KEY_HISTORY_OBSERVATION_FALLING_PERCENTAGE = GlobalConstants.GT_PREFIX
      + "history.observation.falling.percentage";

  /** History quote quality. Date which last time when a history quality update was happened */
  public static final String GLOB_KEY_HISTORYQUOTE_QUALITY_UPDATE_DATE = GlobalConstants.GT_PREFIX
      + "historyquote.quality.update.date";
  public static final String GLOB_KEY_YOUNGEST_SPLIT_APPEND_DATE = GlobalConstants.GT_PREFIX
      + "securitysplit.append.date";
  public static final String GLOB_KEY_YOUNGEST_DIVIDEND_APPEND_DATE = GlobalConstants.GT_PREFIX
      + "securitydividend.append.date";
  public static final String GLOB_KEY_UDF_GENERAL_RECREATE = GlobalConstants.GT_PREFIX + "udf.general.recreate";

  /** Timestamp of last GTNet exchange synchronization with peers. */
  public static final String GLOB_KEY_GTNET_EXCHANGE_SYNC_TIMESTAMP = GlobalConstants.GT_PREFIX
      + "gtnet.exchange.sync.timestamp";
  /** Default value for GTNet exchange sync timestamp - epoch start means never synced. */
  public static final LocalDateTime DEFAULT_GTNET_EXCHANGE_SYNC_TIMESTAMP = LocalDateTime.of(1970, 1, 1, 0, 0, 0);
  public static final String GLOB_KEY_UPDATE_PRICE_BY_EXCHANGE = GlobalConstants.GT_PREFIX + "update.price.by.exchange";
  /**
   * Three-state switch for connector â†” asset class compatibility checking, evaluated against only, 2 enforces
   * server-side AND tells the frontend dropdown to hide incompatible connectors.
   */
  public static final String GLOB_KEY_FORCE_CONNECTOR_MATCH = GlobalConstants.GT_PREFIX + "force.connector.match";

  /**
   * Switch (0 = off, 1 = on) for estimating the disposal costs of the hypothetical sale of every open position from the
   * fee model and the simulation tax model YAML: commission, transaction tax and currency conversion markup.
   */
  public static final String GLOB_KEY_DISPOSAL_COST_ESTIMATE = GlobalConstants.GT_PREFIX + "disposal.cost.estimate";

  /**
   * Id of the import platform holding the Grafioschtrader authored import templates (receipt PDFs, transaction CSV
   * export). A property of the instance rather than of a client: an administrator picks the platform in the import
   * template screen, a tenant only opts in through its use GT import templates flag. Without this row the option is not
   * offered at all.
   */
  public static final String GLOB_KEY_GT_IMPORT_PLATFORM_ID = GlobalConstants.GT_PREFIX + "import.platform.id";

  /** Most lines, including the header, a CSV file of a transaction import may have. Larger files are rejected. */
  public static final String GLOB_KEY_IMPORT_CSV_MAX_LINES = GlobalConstants.GT_PREFIX + "import.csv.max.lines";
  public static final int DEFAULT_IMPORT_CSV_MAX_LINES = 20_000;
  public static final int MIN_IMPORT_CSV_MAX_LINES = 1_000;
  public static final int MAX_IMPORT_CSV_MAX_LINES = 200_000;

  public static final String GLOB_KEY_SOURCE_DEMO_ID_TENANT_DE = GlobalConstants.GT_PREFIX + "source.demo.idtenant.de";
  public static final String GLOB_KEY_SOURCE_DEMO_ID_TENANT_EN = GlobalConstants.GT_PREFIX + "source.demo.idtenant.en";

}
