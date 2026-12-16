package grafioschtrader.rest;

import grafiosch.entities.Globalparameters;
import grafiosch.entities.TenantBase;
import grafiosch.rest.RequestMappings;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.Transaction;
import grafioschtrader.entities.Watchlist;

public interface RequestGTMappings {
  public static final String GT = "gt_";

  public static final String ASSETCLASS_MAP = RequestMappings.API + Assetclass.TABNAME;

  public static final String ALGOASSETCLASS = "algoassetclass";
  public static final String ALGOASSETCLASS_MAP = RequestMappings.API + ALGOASSETCLASS;

  public static final String ALGOSECURITY = "algosecurity";
  public static final String ALGOSECURITY_MAP = RequestMappings.API + ALGOSECURITY;

  public static final String ALGOTOP = "algotop";
  public static final String ALGOTOP_MAP = RequestMappings.API + ALGOTOP;

  public static final String ALGOSTRATEGY = "algostrategy";
  public static final String ALGOSTRATEGY_MAP = RequestMappings.API + ALGOSTRATEGY;

  public static final String ALGO_SIMULATION_RUN_LOG = "algosimulationrunlog";
  public static final String ALGO_SIMULATION_RUN_LOG_MAP = RequestMappings.API + ALGO_SIMULATION_RUN_LOG;

  public static final String STANDINGORDER = "standingorder";
  public static final String STANDINGORDER_MAP = RequestMappings.API + STANDINGORDER;

  public static final String CASHACCOUNT_MAP = RequestMappings.API + Cashaccount.TABNAME;

  public static final String CORRELATION_SET = "correlationset";
  public static final String CORRELATION_SET_MAP = RequestMappings.API + CORRELATION_SET;

  public static final String CURRENCYPAIR_MAP = RequestMappings.API + Currencypair.TABNAME;

  public static final String DIVIDEND_MAP = RequestMappings.API + Dividend.TABNAME;

  public static final String GENERIC_CONNECTOR = "genericconnector";
  public static final String GENERIC_CONNECTOR_MAP = RequestMappings.API + GENERIC_CONNECTOR;

  public static final String GLOBALPARAMETERS_GT_MAP = RequestMappings.API + GT + Globalparameters.TABNAME;

  public static final String GTNET_MESSAGE = "gtnetmessage";
  public static final String GTNET_MESSAGE_MAP = RequestMappings.API + GTNET_MESSAGE;

  public static final String GTNET_MESSAGE_ANSWER = "gtnetmessageanswer";
  public static final String GTNET_MESSAGE_ANSWER_MAP = RequestMappings.API + GTNET_MESSAGE_ANSWER;

  public static final String GTNETEXCHANGE = "gtnetexchange";
  public static final String GTNETEXCHANGE_MAP = RequestMappings.API + GTNETEXCHANGE;

  public static final String GTNETCONFIGENTITY = "gtnetconfigentity";
  public static final String GTNETCONFIGENTITY_MAP = RequestMappings.API + GTNETCONFIGENTITY;

  public static final String GTNETSECURITYLOOKUP = "gtnetsecuritylookup";
  public static final String GTNETSECURITYLOOKUP_MAP = RequestMappings.API + GTNETSECURITYLOOKUP;

  public static final String PPIMPORT = "ppimport";
  public static final String PPIMPORT_MAP = RequestMappings.API + PPIMPORT;
  public static final String SECURITYLOOKUP = "securitylookup";
  public static final String SECURITYLOOKUP_MAP = RequestMappings.API + SECURITYLOOKUP;

  public static final String CURRENCYPAIRLOOKUP = "currencypairlookup";
  public static final String CURRENCYPAIRLOOKUP_MAP = RequestMappings.API + CURRENCYPAIRLOOKUP;

  public static final String GTNETSECURITYIMPHEAD = "gtnetsecurityimphead";
  public static final String GTNETSECURITYIMPHEAD_MAP = RequestMappings.API + GTNETSECURITYIMPHEAD;

  public static final String GTNETSECURITYIMPPOS = "gtnetsecurityimppos";
  public static final String GTNETSECURITYIMPPOS_MAP = RequestMappings.API + GTNETSECURITYIMPPOS;

  public static final String HISTORYQUOTE_MAP = RequestMappings.API + Historyquote.TABNAME;

  public static final String HISTORYQUOTE_LEGACY = "historyquotelegacy";
  public static final String HISTORYQUOTE_LEGACY_MAP = RequestMappings.API + HISTORYQUOTE_LEGACY;

  public static final String HISTORYQUOTE_PERIOD = "historyquoteperiod";
  public static final String HISTORYQUOTE_PERDIO_MAP = RequestMappings.API + HISTORYQUOTE_PERIOD;

  public static final String HOLDING = "holding";
  public static final String HOLDING_MAP = RequestMappings.API + HOLDING;

  public static final String PERFORMANCE_BENCHMARK = "performancebenchmark";
  public static final String PERFORMANCE_BENCHMARK_MAP = RequestMappings.API + PERFORMANCE_BENCHMARK;

  public static final String IMPORTTRANSACTION_PLATFORM = "importtransactionplatform";
  public static final String IMPORTTRANSACTION_PLATFORM_MAP = RequestMappings.API + IMPORTTRANSACTION_PLATFORM;

  public static final String IMPORTTRANSACTIONHEAD = "importtransactionhead";
  public static final String IMPORTTRANSACTIONHEAD_MAP = RequestMappings.API + IMPORTTRANSACTIONHEAD;

  public static final String IMPORTTRANSACTIONPOS = "importtransactionpos";
  public static final String IMPORTTRANSACTIONPOS_MAP = RequestMappings.API + IMPORTTRANSACTIONPOS;

  public static final String IMPORTTRANSACTIONTEMPLATE = "importtransactiontemplate";
  public static final String IMPORTTRANSACTIONTEMPLATE_MAP = RequestMappings.API + IMPORTTRANSACTIONTEMPLATE;

  public static final String INSTRUMENT_LOGO = "instrumentlogo";
  public static final String INSTRUMENT_LOGO_MAP = RequestMappings.API + INSTRUMENT_LOGO;

  public static final String BANKRUPTSECURITY = "bankruptsecurity";
  public static final String BANKRUPTSECURITY_MAP = RequestMappings.API + BANKRUPTSECURITY;

  public static final String SECURITYCURRENCYDEFECT = "securitycurrencydefect";
  public static final String SECURITYCURRENCYDEFECT_MAP = RequestMappings.API + SECURITYCURRENCYDEFECT;

  public static final String RISKFREERATEMAPPING = "riskfreeratemapping";
  public static final String RISKFREERATEMAPPING_MAP = RequestMappings.API + RISKFREERATEMAPPING;

  public static final String MULTIPLE_REQUEST_TO_ONE = "multiplerequesttoone";
  public static final String MULTIPLE_REQUEST_TO_ONE_MAP = RequestMappings.API + MULTIPLE_REQUEST_TO_ONE;

  public static final String PORTFOLIO_MAP = RequestMappings.API + Portfolio.TABNAME;

  public static final String SECURITYACCOUNT_MAP = RequestMappings.API + Securityaccount.TABNAME;

  public static final String STOCKEXCHANGE_MAP = RequestMappings.API + Stockexchange.TABNAME;

  public static final String SECURITY_MAP = RequestMappings.API + Security.TABNAME;

  public static final String SECTOR = "sector";
  public static final String SECTOR_MAP = RequestMappings.API + SECTOR;

  public static final String SECURITY_OUTSIDE_ACTIVE_RANGE = "securityoutsideactiverange";
  public static final String SECURITY_OUTSIDE_ACTIVE_RANGE_MAP = RequestMappings.API + SECURITY_OUTSIDE_ACTIVE_RANGE;

  public static final String SECURITYSPLIT_MAP = RequestMappings.API + Securitysplit.TABNAME;

  public static final String TRADINGDAYSMINUS = "tradingdaysminus";
  public static final String TRADINGDAYSMINUS_MAP = RequestMappings.API + TRADINGDAYSMINUS;

  public static final String TRADINGDAYSPLUS = "tradingdaysplus";
  public static final String TRADINGDAYSPLUS_MAP = RequestMappings.API + TRADINGDAYSPLUS;

  public static final String TRADINGPLATFORMPLAND = "tradingplatformplan";
  public static final String TRADINGPLATFORMPLAND_MAP = RequestMappings.API + TRADINGPLATFORMPLAND;

  public static final String TRADINGCALENDARRULESET = "tradingcalendarruleset";
  public static final String TRADINGCALENDARRULESET_MAP = RequestMappings.API + TRADINGCALENDARRULESET;

  public static final String TAXYEARCORRECTION = "taxyearcorrection";
  public static final String TAXYEARCORRECTION_MAP = RequestMappings.API + TAXYEARCORRECTION;

  public static final String TRANSACTION_MAP = RequestMappings.API + Transaction.TABNAME;

  public static final String WATCHLIST_MAP = RequestMappings.API + Watchlist.TABNAME;

  public static final String UDFMETADATASECURITY = "udfmetadatasecurity";
  public static final String UDF_METADATA_SECURITY_MAP = RequestMappings.API + UDFMETADATASECURITY;

  public static final String USER_CHART_SHAPE = "userchartshape";
  public static final String USER_CHART_SHAPE_MAP = RequestMappings.API + USER_CHART_SHAPE;

  public static final String TENANT_MAP = RequestMappings.API + TenantBase.TABNAME;

  // Used for path part
  public static final String SECURITY_DATAPROVIDER_INTRA_HISTORICAL_RESPONSE = "/dataproviderresponse/";

//Used for path part
  public static final String SECURITY_DATAPROVIDER_DIV_SPLIT_HISTORICAL_RESPONSE = "/dataproviderdivsplitresponse/";

}
