import { GlobalSessionNames } from '../lib/global.session.names';
import { GlobalGTSessionNames } from './global.gt.session.names';
import { BaseSettings } from '../lib/base.settings';

export class AppSettings {
  // Entities
  public static readonly ALGO_TOP = 'AlgoTop';
  public static readonly ALGO_ASSETCLASS = 'AlgoAssetclass';
  public static readonly ALGO_SECURITY = 'AlgoSecurity';
  public static readonly ALGO_STRATEGY = 'AlgoStrategy';
  public static readonly ASSETCLASS = 'Assetclass';
  public static readonly CASHACCOUNT = 'Cashaccount';

  public static readonly CURRENCYPAIR = 'Currencypair';
  public static readonly DIVIDEND = 'Dividend';

  public static readonly GT_NET_MESSAGE = 'GNetMessage';
  public static readonly HISTORYQUOTE = 'Historyquote';
  public static readonly HISTORYQUOTE_LEGACY = 'HistoryquoteLegacy';
  public static readonly HISTORYQUOTE_PERIOD = 'HistoryquotePeriod';
  public static readonly IMPORT_TRANSACTION_HEAD = 'ImportTransactionHead';
  public static readonly IMPORT_TRANSACTION_PLATFORM = 'ImportTransactionPlatform';
  public static readonly IMPORT_TRANSACTION_POS = 'ImportTransactionPos';
  public static readonly IMPORT_TRANSACTION_TEMPLATE = 'ImportTransactionTemplate';
  public static readonly INSTRUMENT_LOGO = 'InstrumentLogo';

  public static readonly PORTFOLIO = 'Portfolio';

  public static readonly STANDING_ORDER = 'StandingOrder';
  public static readonly SECURITY = 'Security';
  public static readonly SECURITYCURRENCY = 'Securitycurrency';
  public static readonly SECURITY_SPLIT = 'Securitysplit';
  public static readonly SECURITYACCOUNT = 'Securityaccount';
  public static readonly STOCKEXCHANGE = 'Stockexchange';

  public static readonly TRANSACTION = 'Transaction';
  public static readonly TRADING_DAYS_MINUS = 'TradingDaysMinus';
  public static readonly TRADING_DAYS_PLUS = 'TradingDaysPlus';
  public static readonly GENERIC_CONNECTOR_DEF = 'GenericConnectorDef';
  public static readonly TRADING_PLATFORM_PLAN = 'TradingPlatformPlan';
  public static readonly TRADING_CALENDAR_RULE_SET = 'TradingCalendarRuleSet';

  public static readonly SECURITY_ACTION = 'SecurityAction';
  public static readonly UDF_METADATA_SECURITY = 'UDFMetadataSecurity';

  public static readonly WATCHLIST = 'Watchlist';

  // Keywords
  public static readonly GT_ = 'gt_';

  public static readonly ALGO_TOP_KEY = AppSettings.ALGO_TOP.toLowerCase();
  public static readonly ALGO_ASSETCLASS_KEY = AppSettings.ALGO_ASSETCLASS.toLowerCase();
  public static readonly ALGO_SECURITY_KEY = AppSettings.ALGO_SECURITY.toLowerCase();
  public static readonly ALGO_STRATEGY_KEY = AppSettings.ALGO_STRATEGY.toLowerCase();
  public static readonly ALGO_STRATEGY_DEFINITION = 'algostrategydefinition';

  public static readonly TOKEN_VERIFY_KEY = 'tokenverify';
  public static readonly ASSETCLASS_KEY = AppSettings.ASSETCLASS.toLowerCase();
  public static readonly CORRELATION_SET_KEY = 'correlationset';
  public static readonly CORRELATION_CHART = 'correlationchart';
  /** Prefix of the general purpose chart id of the dividend chart, followed by the security id */
  public static readonly DIVIDEND_METRICS_CHART = 'dividendmetricschart';

  public static readonly WATCHLIST_KEY = AppSettings.WATCHLIST.toLowerCase();
  /** Tab of the watchlist root node with the correlation matrix, the default tab. */
  public static readonly CORRELATION_TAB_KEY = 'correlation';
  /** Tab of the watchlist root node listing the instruments whose connectors or product links need a repair. */
  public static readonly INSTRUMENT_DEFECT_TAB_KEY = 'instrumentdefects';
  /** REST resource of the instrument defects. */
  public static readonly SECURITYCURRENCY_DEFECT_KEY = 'securitycurrencydefect';
  public static readonly SECURITY_DIVIDEND_KEY = AppSettings.DIVIDEND.toLowerCase();

  public static readonly USER_MESSAGE_KEY = 'usermessage';
  public static readonly WATCHLIST_TAB_MENU_KEY = 'wachtlistTabMenu';
  public static readonly WATCHLIST_PERFORMANCE_KEY = 'watchlistperformance';
  public static readonly WATCHLIST_PRICE_FEED_KEY = 'watchlistpricefeed';
  public static readonly WATCHLIST_DIVIDEND_SPLIT_FEED_KEY = 'watchlistdividendsplitfeed';
  public static readonly WATCHLIST_INDICATOR_KEY = 'watchlistindicator';
  public static readonly WATCHLIST_TREEMAP_KEY = 'watchlisttreemap';
  public static readonly WATCHLIST_INDICATOR_TABLE_SETTINGS_STORE = 'u_watchlist_indicator_1';
  /** Column settings of the holdings reports on SecurityaccountBaseTable, followed by the key of the grouping. */
  public static readonly SECURITYACCOUNT_TABLE_SETTINGS_STORE = 'u_securityaccount_1';
  public static readonly WATCHLIST_UDF_KEY = 'watchlistudf';
  public static readonly TRANSACTION_KEY = AppSettings.TRANSACTION.toLowerCase();

  public static readonly HOLDING_KEY = 'holding';
  public static readonly MULTIPLE_REQUEST_TO_ONE_KEY = 'multiplerequesttoone';
  public static readonly STOCKEXCHANGE_KEY = AppSettings.STOCKEXCHANGE.toLowerCase();
  public static readonly SECURITY_KEY = AppSettings.SECURITY.toLowerCase();
  public static readonly INSTRUMENT_LOGO_KEY = AppSettings.INSTRUMENT_LOGO.toLowerCase();
  public static readonly SECURITY_SPLIT_KEY = AppSettings.SECURITY_SPLIT.toLowerCase();
  public static readonly SECURITYACCOUNT_KEY = AppSettings.SECURITYACCOUNT.toLowerCase();
  public static readonly TRADING_CALENDAR_GLOBAL_KEY = 'tradingcalendarglobal';
  public static readonly SECURITY_HISTORY_QUALITY_KEY = 'historyquotequality';
  public static readonly SECURITY_ACTION_KEY = 'securityaction';
  public static readonly TAX_DATA_KEY = 'taxdata';
  /** Route of the simulation run log tab in the administrator view and the path of its REST resource. */
  public static readonly ALGO_SIMULATION_RUN_LOG_KEY = 'algosimulationrunlog';
  /** Route of the tab of securities traded outside their active range in the administrator view and of its REST path. */
  public static readonly SECURITY_OUTSIDE_ACTIVE_RANGE_KEY = 'securityoutsideactiverange';
  public static readonly TAX_YEAR_CORRECTION_KEY = 'taxyearcorrection';
  public static readonly USER_CHART_SHAPE_KEY = 'userchartshape';

  public static readonly GT_NET_TAB_MENU_KEY = 'gtnettabmenu';
  public static readonly GT_NET_CONFIG_ENTITY = 'GNetConfigEntity';
  public static readonly GT_NET_EXCHANGE_KEY = 'gtnetexchange';
  public static readonly GT_NET_EXCHANGE_SECURITIES_KEY = 'securities';
  public static readonly GT_NET_EXCHANGE_CURRENCYPAIRS_KEY = 'currencypairs';
  public static readonly GT_NET_SECURITY_LOOKUP_KEY = 'gtnetsecuritylookup';
  public static readonly SECURITY_LOOKUP_KEY = 'securitylookup';
  public static readonly CURRENCYPAIR_LOOKUP_KEY = 'currencypairlookup';
  public static readonly GT_NET_SECURITY_IMP_HEAD = 'GTNetSecurityImpHead';
  public static readonly GT_NET_SECURITY_IMP_HEAD_KEY = 'gtnetsecurityimphead';
  public static readonly GT_NET_SECURITY_IMP_POS = 'GTNetSecurityImpPos';
  public static readonly GT_NET_SECURITY_IMP_POS_KEY = 'gtnetsecurityimppos';
  public static readonly GT_NET_SECURITY_IMPORT_KEY = 'gtnetsecurityimport';
  public static readonly TRADING_DAYS_MINUS_KEY = AppSettings.TRADING_DAYS_MINUS.toLowerCase();
  public static readonly TRADING_DAYS_PLUS_KEY = AppSettings.TRADING_DAYS_PLUS.toLowerCase();
  public static readonly IMPORT_TRANSACTION_HEAD_KEY = AppSettings.IMPORT_TRANSACTION_HEAD.toLowerCase();
  public static readonly IMPORT_TRANSACTION_POS_KEY = AppSettings.IMPORT_TRANSACTION_POS.toLowerCase();
  public static readonly GENERIC_CONNECTOR_KEY = 'genericconnector';
  public static readonly TRADING_PLATFORM_PLAN_KEY = AppSettings.TRADING_PLATFORM_PLAN.toLowerCase();
  public static readonly TRADING_CALENDAR_RULE_SET_KEY = AppSettings.TRADING_CALENDAR_RULE_SET.toLowerCase();
  /** Child routes of the stock exchange tab menu, which hosts the exchanges and their calendar rule sets. */
  public static readonly STOCKEXCHANGE_TAB_EXCHANGES_KEY = 'exchanges';
  public static readonly STOCKEXCHANGE_TAB_RULE_SETS_KEY = 'rulesets';
  public static readonly IMP_TRANS_PLATFORM_KEY = AppSettings.IMPORT_TRANSACTION_PLATFORM.toLowerCase();
  public static readonly IMP_TRANS_TEMPLATE_KEY = AppSettings.IMPORT_TRANSACTION_TEMPLATE.toLowerCase();
  public static readonly BANKRUPT_SECURITY = 'BankruptSecurity';
  public static readonly BANKRUPT_SECURITY_KEY = 'bankruptsecurity';
  public static readonly RISK_FREE_RATE_MAPPING_KEY = 'riskfreeratemapping';
  public static readonly CASHACCOUNT_KEY = AppSettings.CASHACCOUNT.toLowerCase();
  public static readonly CURRENCYPAIR_KEY = AppSettings.CURRENCYPAIR.toLowerCase();
  public static readonly CURRENCY_KEY = 'currency';
  public static readonly PORTFOLIO_KEY = AppSettings.PORTFOLIO.toLowerCase();

  public static readonly DEPOT_KEY = 'depot';
  public static readonly PERFORMANCE_KEY = 'performance';
  public static readonly PERFORMANCE_TAB_KEY = 'performancetabmenu';
  public static readonly EOD_DATA_QUALITY_KEY = 'eoddataquality';
  /** Period performance per security, a tab beside the period performance of the client and of a portfolio. */
  public static readonly SECURITY_PERFORMANCE_KEY = 'securityperformance';
  public static readonly DEPOT_CASH_KEY = 'depotcash';
  public static readonly LOOK_THROUGH_KEY = 'lookthrough';
  public static readonly LOOK_THROUGH_ADMIN_KEY = BaseSettings.ADMIN_ONLY_KEY + '/' + AppSettings.LOOK_THROUGH_KEY;
  public static readonly SECTOR_KEY = 'sector';
  public static readonly SECTOR_MARKET_CLASS_KEY = 'sectormarketclass';
  public static readonly SECTOR_MAPPING_KEY = 'sectormapping';
  public static readonly SECTOR_CONFLICT_KEY = 'sectorconflict';
  public static readonly SECTOR_COMPANY_KEY = 'sectorcompany';
  public static readonly SECTOR_REPLICATION_KEY = 'sectorreplication';
  public static readonly HISTORYQUOTE_KEY = AppSettings.HISTORYQUOTE.toLowerCase();
  public static readonly HISTORYQUOTE_LEGACY_KEY = AppSettings.HISTORYQUOTE_LEGACY.toLowerCase();
  public static readonly HISTORYQUOTE_P_KEY = AppSettings.HISTORYQUOTE_KEY + 's';
  public static readonly HISTORYQUOTE_PERIOD_KEY = AppSettings.HISTORYQUOTE_PERIOD.toLowerCase();
  public static readonly CURRENCIES_P_KEY = 'currencies';
  public static readonly COST_BASIS_METHODS_P_KEY = 'costbasismethods';
  public static readonly FUND_TAX_CLASSES_P_KEY = 'fundtaxclasses';
  public static readonly TAX_WITHHOLDINGS_P_KEY = 'taxwithholdings';

  public static readonly UDF_METADATA_SECURITY_KEY = AppSettings.UDF_METADATA_SECURITY.toLowerCase();

  public static readonly TIME_SERIE_QUOTES = 'timeSerieQuotes';
  public static readonly SECURITY_POSITION_CHART = 'securityPositionChart';
  public static readonly SEASONALITY = 'seasonality';
  /** Lower display area route of the income charts of the dividends view. */
  public static readonly TENANT_DIVIDENDS_CHART = 'tenantdividendschart';
  /** Lower display area route of the charts of the report "security asset classes with cash". */
  public static readonly DEPOT_CASH_CHART = 'depotcashchart';
  /** Lower display area route of the treemap, sunburst or bars of the sector allocation. */
  public static readonly SECTOR_ALLOCATION_CHART = 'sectorallocationchart';
  /** Lower display area route of the charts of the view "Performance by security". */
  public static readonly SECURITY_PERFORMANCE_CHART = 'securityperformancechart';
  /** Lower display area route of the chart of the view "Period performance". */
  public static readonly PERFORMANCE_PERIOD_CHART = 'performanceperiodchart';
  public static readonly CHART_GENERAL_PURPOSE = 'chartgeneralpurpose';
  /** Chart id of the equity curve of a completed historical replay. */
  public static readonly SIMULATION_EQUITY_KEY = 'simulationequity';

  public static readonly MAIN_BOTTOM = 'mainbottom';
  public static readonly PORTFOLIO_SUMMARY_KEY = 'portfolioSummary';
  public static readonly PORTFOLIO_TRANSACTION_KEY = 'portfoliotransaction';
  public static readonly TENANT_TAB_MENU_KEY = 'tenantTabMenu';
  public static readonly PROPOSE_CHANGE_TAB_MENU_KEY = 'proposeChangeTabMenu';
  public static readonly PORTFOLIO_TAB_MENU_KEY = 'portfolioTabMenu';
  public static readonly SECURITYACCOUNT_TAB_MENU_KEY = 'securityaccountTabMenu';
  public static readonly SECURITYACCOUNT_IMPORT_TAB_MENU_KEY = 'securityaccountImportTabMenu';
  public static readonly SECURITYACCOUNT_IMPORT_KEY = 'securityaccountImport';
  public static readonly SECURITYACCOUNT_GTNET_IMPORT_KEY = 'securityaccountGtnetImport';
  public static readonly DIVIDENDS_ROUTER_KEY = 'portfolioDividens';
  public static readonly REALIZED_GAINS_ROUTER_KEY = 'realizedGains';
  public static readonly TRANSACTION_COST_KEY = 'portfoliotranscost';
  public static readonly TRANSACTION_COST_SUMMARY_KEY = 'transcostsummary';
  public static readonly FEE_MODEL_COMPARISON_KEY = 'feemodelcomparison';
  public static readonly STRATEGY_KEY = 'strategy';
  public static readonly ALGO_OVERVIEW_KEY = 'algooverview';
  /** Tab of the rule-based trading root with the standalone alerts, the default tab. */
  public static readonly ALGO_ALERT_TAB_KEY = 'algoalerts';
  /** Tab of the rule-based trading root comparing the replays of all simulation environments. */
  public static readonly SIMULATION_COMPARISON_KEY = 'simulationcomparison';
  public static readonly SIMULATION_RUN_KEY = 'simulationrun';
  public static readonly SIMULATION_RUN_TAB_MENU_KEY = 'replayTabMenu';
  public static readonly SIMULATION_RUN_SETTINGS_KEY = 'replaysettings';
  public static readonly SIMULATION_RUN_BENCHMARK_KEY = 'replaybenchmark';
  public static readonly STANDING_ORDER_KEY = AppSettings.STANDING_ORDER.toLowerCase();
  public static readonly STANDING_ORDER_TAB_KEY = 'standingordertabmenu';
  public static readonly TENANT_STANDING_ORDER_CASHACCOUNT = 'tenantstandingordercashaccount';
  public static readonly TENANT_STANDING_ORDER_SECURITY = 'tenantstandingordersecurity';
  public static readonly TENANT_TRANSACTION = 'tenanttransaction';
  public static readonly CASHACCOUNT_DETAIL_ROUTE_KEY = 'cashaccountDetail';
  public static readonly SECURITYACCOUNT_SUMMERY_ROUTE_KEY = 'securityaccountSummery';
  public static readonly GT_GLOBALPARAMETERS_P_KEY = AppSettings.GT_ + BaseSettings.GLOBALPARAMETERS.toLowerCase();
  public static readonly SECURITYACCOUNT_EMPTY_ROUTE_KEY = 'securityaccountEmpty';
  public static readonly SECURITYACCOUNT_SUMMARIES_ROUTE_KEY = 'securityaccountSummaries';

  // Special keywords
  public static readonly PREFIX_ALGO_FIELD = 'ALGO_F_';

  public static readonly CATEGORY_TYPE = 'categoryType';

  public static readonly DEFAULT_LANGUAGE = 'en';

  /**
   * Base URL for external help documentation.
   * Used to construct help page links in the format: {HELP_URL_BASE}/{language}/{helpId}
   */
  public static readonly HELP_URL_BASE = '//grafioschtrader.github.io/gt-user-manual';

  public static readonly ICONNAME_CIRCLE_EMTPY = 'pi pi-circle gt-icon';
  public static readonly ICONNAME_CIRCLE_CHECK = 'pi pi-circle-on gt-icon';

  // Save table configuration in local storage
  public static readonly WATCHLIST_PERFORMANCE_TABLE_SETTINGS_STORE = 'u_watchlist_performance_3';
  public static readonly WATCHLIST_PRICE_FEED_TABLE_SETTINGS_STORE = 'u_watchlist_price_feed_3';
  public static readonly WATCHLIST_UDF_TABLE_SETTINGS_STORE = 'u_watchlist_udf_1';
  public static readonly WATCHLIST_DIVIDEND_SPLIT_FEED_TABLE_SETTINGS_STORE = 'u_watchlist_dividend_split_feed_4';
  public static readonly IMPORT_TRANSACTION_POS_TABLE_SETTINGS_STORE = 'u_importtransactionpos_2';
  public static readonly HISTORYQUOTE_TABLE_SETTINGS_STORE = 'u_historyquote_01';
  public static readonly FEE_MODEL_COMPARISON_TABLE_SETTINGS_STORE = 'u_fee_model_comparison_1';
  public static readonly INSTRUMENT_DEFECT_TREETABLE_SETTINGS_STORE = 'u_instrument_defect_treetable_1';
  public static readonly SECURITY_ACTION_TREETABLE_SETTINGS_STORE = 'u_security_action_treetable_1';
  public static readonly TRANSACTION_SECURITY_TABLE_SETTINGS_STORE = 'u_transaction_security_1';
  public static readonly TENANT_CASHACCOUNT_SUMMARY_TABLE_SETTINGS_STORE = 'u_tenant_cashaccount_summary_1';
  public static readonly PORTFOLIO_CASHACCOUNT_SUMMARY_TABLE_SETTINGS_STORE = 'u_portfolio_cashaccount_summary_1';
  public static readonly WATCHLIST_FILTER_SORT_STORE = 'u_watchlist_filter_sort_1';

  // Save others in local storage
  public static readonly TA_INDICATORS_STORE = 'ta_indicator_';
  public static readonly CHART_SHAPES_STORE = 'chart_shapes_';
  public static readonly DIV_SECURITYACCOUNTS = 'div_securityaccounts';
  public static readonly DIV_CASHACCOUNTS = 'div_cashaccounts';
  public static readonly DIV_CHART_TYPE = 'div_chart_type';
  public static readonly REALIZED_GAINS_SECURITYACCOUNTS = 'realized_gains_securityaccounts';
  public static readonly DEPOT_CASH_CHART_TYPE = 'depotcash_chart_type';
  public static readonly SECURITY_PERFORMANCE_CHART_TYPE = 'securityperformance_chart_type';
  public static readonly PERFORMANCE_PERIOD_CHART_MODE = 'performanceperiod_chart_mode';
  public static readonly SECURITY_POSITION_CHART_TYPE = 'securityposition_chart_type';
  /** User setting of the view of the sector allocation chart. */
  public static readonly SECTOR_ALLOCATION_CHART_TYPE = 'sectorallocation_chart_type';
  public static readonly WATCHLIST_PERFORMANCE_TIMEFRAME_STORE = 'u_watchlist_performance_timeframe_1';
  public static readonly WATCHLIST_PERFORMANCE_INCLUDE_DIVIDENDS_STORE = 'u_watchlist_performance_include_dividends';
  public static readonly WATCHLIST_PERFORMANCE_POSITION_HEADER_STORE = 'u_watchlist_performance_position_header';

  // Some definitions of property names which are used in more than one class
  public static readonly VALUE_SECURITY_MAIN_CURRENCY_FIELD = 'accountValueSecurityMC';
  public static readonly SUCCESS_FAILED_IMP_TRANS = 'successFailedDirectImpTran';
  public static readonly ID_TRANSACTION_HEAD = 'idTransactionHead';
  public static readonly VALUE_SECURITY_ACCOUNT_HEADER = 'ACCOUNT_RELEVANT';

  public static readonly DIVIDEND_SETTINGS = 'DIVIDEND_SETTINGS';
  public static readonly SPLIT_SETTINGS = 'SPLIT_SETTING';

  public static readonly INSTRUMENT_HEADER = 'I';

  /**
   * Header key of the narrow distribution icon column. A single letter cannot be used as the key itself, as the
   * instrument column does with 'I', because 'D' is already taken by a period unit in the library bundle.
   */
  public static readonly DISTRIBUTION_HEADER = 'DISTRIBUTION_HEADER';

  /** Decimal places for percentage output; populated from the backend login precision map. */
  public static FID_PERCENTAGE_FRACTION = 2;

  public static FID_MAX_CURRENCY_EX_RATE_PRECISION = 20;
  public static FID_MAX_CURRENCY_EX_RATE_FRACTION = 10;
  public static FID_MAX_DIGITS = 22;

  public static FID_MAX_INT_REAL_DOUBLE = AppSettings.FID_MAX_DIGITS - BaseSettings.FID_MAX_FRACTION_DIGITS;
  public static FID_STANDARD_INTEGER_DIGITS = 9;

  public static FID_SMALL_INTEGER_LIMIT = 6;

  public static FID_MAX_INTEGER_DIGITS = 11;

  public static readonly FIELD_SIZE_MAX_G_WEB_URL = 'FIELD_SIZE_MAX_G_WEB_URL';
  public static readonly FIELD_SIZE_MAX_Stockexchange_Website = 'FIELD_SIZE_MAX_Stockexchange_Website';
  /** Portfolio name limit published with the authenticated user's field sizes. */
  public static readonly FIELD_SIZE_MAX_Portfolio_Name = 'FIELD_SIZE_MAX_Portfolio_Name';
  public static readonly FIELD_SIZE_MAX_Security_Ticker_Symbol = 'FIELD_SIZE_MAX_Security_Ticker_Symbol';

  /**
   * Session key holding the id of the simulation environment the user entered. Kept apart from
   * GlobalSessionNames.MAIN_ID_TENANT, which is also set for a managed client and therefore cannot tell the two apart.
   */
  public static readonly SIMULATION_ID_TENANT = 'simulationIdTenant';
}
