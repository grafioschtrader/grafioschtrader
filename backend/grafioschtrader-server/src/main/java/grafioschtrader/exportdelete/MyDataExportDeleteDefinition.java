package grafioschtrader.exportdelete;

import grafiosch.entities.UDFMetadata;
import grafiosch.exportdelete.ExportDefinition;
import grafiosch.exportdelete.ExportDefinition.TENANT_USER;
import grafioschtrader.entities.AIRequestLog;
import grafioschtrader.entities.AlgoAlertEvaluationState;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoAssetclassSecurity;
import grafioschtrader.entities.AlgoEventLog;
import grafioschtrader.entities.AlgoMessageAlert;
import grafioschtrader.entities.AlgoRecommendation;
import grafioschtrader.entities.AlgoRuleStrategy;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoSimulationResult;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.AlgoTopAssetSecurity;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.BankruptSecurity;
import grafioschtrader.entities.BondIssuer;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.CorrelationSet;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.EquityIssueListing;
import grafioschtrader.entities.FundBondHolding;
import grafioschtrader.entities.FundHolding;
import grafioschtrader.entities.GTNetSecurityImpHead;
import grafioschtrader.entities.GTNetSecurityImpPos;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.GenericConnectorFieldMapping;
import grafioschtrader.entities.GenericConnectorHttpHeader;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.HistoryquoteLegacy;
import grafioschtrader.entities.HistoryquotePeriod;
import grafioschtrader.entities.IctaxExchangeRate;
import grafioschtrader.entities.IctaxPayment;
import grafioschtrader.entities.IctaxSecurityTaxData;
import grafioschtrader.entities.ImportTransactionHead;
import grafioschtrader.entities.ImportTransactionPlatform;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionPosFailed;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.entities.InstrumentLogo;
import grafioschtrader.entities.MicProviderMap;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.RiskFreeRateMapping;
import grafioschtrader.entities.SecaccountTradingPeriod;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.SecurityCommodityWeight;
import grafioschtrader.entities.SecurityDerivedLink;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.entities.SecuritySectorWeight;
import grafioschtrader.entities.SecurityTransfer;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitycashaccount;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.SecuritycurrencyDefect;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.StandingOrder;
import grafioschtrader.entities.StandingOrderCashaccount;
import grafioschtrader.entities.StandingOrderFailure;
import grafioschtrader.entities.StandingOrderSecurity;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.StockexchangeMic;
import grafioschtrader.entities.TaxCountry;
import grafioschtrader.entities.TaxUpload;
import grafioschtrader.entities.TaxYear;
import grafioschtrader.entities.TaxYearCorrection;
import grafioschtrader.entities.TradingCalendarRuleSet;
import grafioschtrader.entities.TradingDaysMinus;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.entities.UDFDataFill;
import grafioschtrader.entities.UDFMetadataSecurity;
import grafioschtrader.entities.UserChartShape;
import grafioschtrader.entities.Watchlist;
import grafioschtrader.entities.WatchlistIndicatorColumn;
import grafioschtrader.types.CompanyKeyOrigin;
import grafioschtrader.types.DecisionOrigin;
import grafioschtrader.types.SectorSource;

/**
 * Delete the user's data from this database and export his data for later import into his personal database.<br>
 *
 * <ul>
 * <li>ai_request_log is operational history and is deleted, never exported.
 * <li>tenant_ai_provider contains instance-encrypted secrets and is deleted, never exported or transferred.
 * <li>hold_* tables are not exported they should rebuild with import</li>
 * <li>mail* tables are not exported, they have a relation to others users</li>
 * <li>{@link grafiosch.entities.TaskDataChange} is not exported
 * <li>security_fundamental is derived data that the weekly fundamental data load rebuilds; it is written only by the
 * system and is not exported</li>
 * </ul>
 * The complete list of tables that appear in neither this array nor the library array, each with its reason, is kept in
 * {@code ExportDefinitionCoverageTest}, which fails for a table that is in no array and not in that list.
 */
public class MyDataExportDeleteDefinition {
  // The instruments of the tenant's algo hierarchy. They are exported exactly like the instruments of a watchlist, so
  // every query with a watchlist branch carries a matching branch over this join. The AlgoTop's own watchlist is
  // already covered by the watchlist branches.
  private static final String ALGO_SECURITY_FROM = AlgoTopAssetSecurity.TABNAME + " tas JOIN " + AlgoSecurity.TABNAME
      + " a ON a.id_algo_assetclass_security = tas.id_algo_assetclass_security";
  // Securities the tenant references outside watchlists, transactions and the algo hierarchy: the security of a
  // savings plan, which need not be bought yet, and the security a GTNet import position created or matched. Every
  // query with an algo branch carries a matching branch over this derived table, whose column is id_securitycurrency.
  private static final String ORDER_IMPORT_SECURITY_FROM = """
      (SELECT sos.id_securitycurrency FROM standing_order so JOIN standing_order_security sos ON sos.id_standing_order = so.id_standing_order
      WHERE so.id_tenant = ?
      UNION SELECT p.id_securitycurrency FROM gt_net_security_imp_head h JOIN gt_net_security_imp_pos p
      ON p.id_gt_net_security_imp_head = h.id_gt_net_security_imp_head WHERE h.id_tenant = ? AND p.id_securitycurrency IS NOT NULL) o""";
  // Currency pairs a standing order converts with. They need not occur in any transaction yet, so the transaction based
  // branches of the currency pair queries miss them. The column of the derived table is id_currency_pair.
  private static final String ORDER_CURRENCYPAIR_FROM = """
      (SELECT sos.id_currency_pair FROM standing_order so JOIN standing_order_security sos ON sos.id_standing_order = so.id_standing_order
      WHERE so.id_tenant = ? AND sos.id_currency_pair IS NOT NULL
      UNION SELECT soc.id_currency_pair FROM standing_order so JOIN standing_order_cashaccount soc ON soc.id_standing_order = so.id_standing_order
      WHERE so.id_tenant = ? AND soc.id_currency_pair IS NOT NULL) oc""";
  private static String ALGO_RULE_STRATEGY_PARAM_SELDEL = String.format(
      "ap.* FROM %s ap JOIN %s ars ON ap.id_algo_rule_strategy = ars.id_algo_rule_strategy WHERE ars.id_tenant = ?",
      AlgoRuleStrategy.ALGO_RULE_STRATEGY_PARAM, AlgoRuleStrategy.TABNAME);
  private static String ALGO_STRATEGY_SELDEL = String.format(
      "a.* FROM %s a JOIN %s ars ON a.id_algo_rule_strategy = ars.id_algo_rule_strategy WHERE ars.id_tenant = ?",
      AlgoStrategy.TABNAME, AlgoRuleStrategy.TABNAME);
  private static String ALGO_ASSETCLASS_SECURITY_SELDEL = String.format(
      "a.* FROM %s a JOIN %s tas ON a.id_algo_assetclass_security = tas.id_algo_assetclass_security WHERE tas.id_tenant = ?",
      AlgoAssetclassSecurity.TABNAME, AlgoTopAssetSecurity.TABNAME);
  private static String ALGO_TOP_SELDEL = String.format(
      "a.* FROM %s a JOIN %s tas ON a.id_algo_assetclass_security = tas.id_algo_assetclass_security WHERE tas.id_tenant = ?",
      AlgoTop.TABNAME, AlgoTopAssetSecurity.TABNAME);
  private static String ALGO_SECURITY_SELDEL = String.format(
      "s.* FROM %s s JOIN %s tas ON s.id_algo_assetclass_security = tas.id_algo_assetclass_security WHERE tas.id_tenant = ?",
      AlgoSecurity.TABNAME, AlgoTopAssetSecurity.TABNAME);
  private static String ALGO_ASSETCLASS_SELDEL = String.format(
      "a.* FROM %s a JOIN %s tas ON a.id_algo_assetclass_security = tas.id_algo_assetclass_security WHERE tas.id_tenant = ?",
      AlgoAssetclass.TABNAME, AlgoTopAssetSecurity.TABNAME);
  private static String CASHACCOUNT_SELDEL = String.format(
      "c.* FROM %s c, %s sc WHERE sc.id_tenant = ? AND sc.id_securitycash_account = c.id_securitycash_account",
      Cashaccount.TABNAME, Securitycashaccount.TABNAME);
  private static String CORRELATION_INSTRUMENT_SELDEL = String.format(
      "ci.* FROM %s cs, %s ci WHERE cs.id_tenant = ? AND cs.id_correlation_set = ci.id_correlation_set",
      CorrelationSet.TABNAME, CorrelationSet.TABNAME_CORRELATION_INSTRUMENT);
  private static String DIVIDEND_SELECT = String.format(
      """
          DISTINCT d.* FROM %s d JOIN %s ws ON ws.id_securitycurrency = d.id_securitycurrency JOIN watchlist w ON w.id_watchlist = ws.id_watchlist WHERE w.id_tenant = ?
          UNION SELECT d.* FROM dividend d JOIN security s ON d.id_securitycurrency = s.id_securitycurrency WHERE s.id_tenant_private = ?
          UNION SELECT DISTINCT d.* FROM transaction t JOIN dividend d ON t.id_securitycurrency = d.id_securitycurrency WHERE t.id_tenant = ?
          UNION SELECT d.* FROM %3$s JOIN dividend d ON d.id_securitycurrency = a.id_securitycurrency WHERE tas.id_tenant = ?
          UNION SELECT d.* FROM %4$s JOIN dividend d ON d.id_securitycurrency = o.id_securitycurrency""",
      Dividend.TABNAME, Watchlist.TABNAME_SEC_CUR, ALGO_SECURITY_FROM, ORDER_IMPORT_SECURITY_FROM);
  private static String DIVIDEND_DELETE = String.format(
      "d.* FROM %s d JOIN %s s ON d.id_securitycurrency = s.id_securitycurrency WHERE s.id_tenant_private = ?",
      Dividend.TABNAME, Security.TABNAME);
  private static String SECURITYACCOUNT_SELDEL = String.format(
      "sa.* FROM %s sa, %s sc WHERE sc.id_tenant = ? AND sc.id_securitycash_account = sa.id_securitycash_account",
      Securityaccount.TABNAME, Securitycashaccount.TABNAME);
  // Benchmark instruments of the period performance comparison: the one of the client view and those of the portfolios.
  // An instrument referenced only here must still travel with the export, or the re-import would leave the columns
  // tenant.id_benchmark and portfolio.id_benchmark pointing at nothing.
  private static final String BENCHMARK_IDS = "SELECT t.id_benchmark FROM tenant t WHERE t.id_tenant = ? "
      + "AND t.id_benchmark IS NOT NULL UNION SELECT p.id_benchmark FROM portfolio p WHERE p.id_tenant = ? "
      + "AND p.id_benchmark IS NOT NULL";
  private static String SECURITY_SELECT = """
      s.* FROM watchlist w JOIN watchlist_sec_cur ws ON w.id_watchlist = ws.id_watchlist JOIN security s ON s.id_securitycurrency = ws.id_securitycurrency
      WHERE w.id_tenant = ? UNION SELECT s.* FROM security s WHERE s.id_tenant_private = ? UNION SELECT DISTINCT s.* FROM transaction t JOIN security s ON t.id_securitycurrency = s.id_securitycurrency
      WHERE t.id_tenant = ? UNION SELECT DISTINCT s1.* FROM watchlist w JOIN watchlist_sec_cur ws ON w.id_watchlist = ws.id_watchlist JOIN security s ON s.id_securitycurrency = ws.id_securitycurrency
      JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency JOIN security s1 ON s1.id_securitycurrency = sdl.id_link_securitycurrency
      JOIN securitycurrency sc ON s1.id_securitycurrency = sc.id_securitycurrency WHERE w.id_tenant = ? AND sc.dtype = 'S' UNION SELECT s1.* FROM security s
      JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency JOIN security s1 ON s1.id_securitycurrency = sdl.id_link_securitycurrency
      JOIN securitycurrency sc ON s1.id_securitycurrency = sc.id_securitycurrency WHERE s.id_tenant_private = ? AND sc.dtype = 'S'
      UNION SELECT DISTINCT s1.* FROM transaction t JOIN security s ON t.id_securitycurrency = s.id_securitycurrency
      JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency JOIN security s1 ON s1.id_securitycurrency = sdl.id_link_securitycurrency
      JOIN securitycurrency sc ON s1.id_securitycurrency = sc.id_securitycurrency WHERE t.id_tenant = ? AND sc.dtype = 'S' UNION SELECT s.* FROM correlation_set cs
      JOIN correlation_instrument ci ON cs.id_correlation_set = ci.id_correlation_set JOIN security s ON ci.id_securitycurrency = s.id_securitycurrency WHERE cs.id_tenant = ?
      UNION SELECT s.* FROM risk_free_rate_mapping rfm JOIN security s ON s.id_securitycurrency = rfm.id_securitycurrency
      UNION SELECT s.* FROM %1$s JOIN security s ON s.id_securitycurrency = a.id_securitycurrency WHERE tas.id_tenant = ?
      UNION SELECT s1.* FROM %1$s JOIN security_derived_link sdl ON a.id_securitycurrency = sdl.id_securitycurrency
      JOIN security s1 ON s1.id_securitycurrency = sdl.id_link_securitycurrency JOIN securitycurrency sc ON s1.id_securitycurrency = sc.id_securitycurrency
      WHERE tas.id_tenant = ? AND sc.dtype = 'S'
      UNION SELECT s.* FROM watchlist_indicator_column wic JOIN security s ON s.id_securitycurrency = wic.id_benchmark WHERE wic.id_tenant = ?
      UNION SELECT s.* FROM security s WHERE s.id_securitycurrency IN (%3$s)
      UNION SELECT s1.* FROM security_derived_link sdl JOIN security s1 ON s1.id_securitycurrency = sdl.id_link_securitycurrency
      WHERE sdl.id_securitycurrency IN (%3$s)
      UNION SELECT s.* FROM %2$s JOIN security s ON s.id_securitycurrency = o.id_securitycurrency
      UNION SELECT s1.* FROM %2$s JOIN security_derived_link sdl ON o.id_securitycurrency = sdl.id_securitycurrency
      JOIN security s1 ON s1.id_securitycurrency = sdl.id_link_securitycurrency JOIN securitycurrency sc ON s1.id_securitycurrency = sc.id_securitycurrency
      WHERE sc.dtype = 'S'"""
      .formatted(ALGO_SECURITY_FROM, ORDER_IMPORT_SECURITY_FROM, BENCHMARK_IDS);
  private static String SECURITY_DELETE = String.format("FROM %s WHERE id_tenant_private = ?", Security.TABNAME);
  private static String SECURITY_DERIVED_LINK = String.format(
      """
          sdl.* FROM %s w JOIN %s wsc ON w.id_watchlist = wsc.id_watchlist JOIN %s s ON wsc.id_securitycurrency = s.id_securitycurrency
          JOIN security_derived_link sdl ON sdl.id_securitycurrency = s.id_securitycurrency WHERE w.id_tenant = ?
          UNION SELECT sdl.* FROM security s JOIN securitycurrency sc ON s.id_securitycurrency = sc.id_securitycurrency
          JOIN security_derived_link sdl ON sdl.id_securitycurrency = s.id_securitycurrency WHERE s.id_tenant_private = ?
          UNION SELECT sdl.* FROM %4$s JOIN security_derived_link sdl ON sdl.id_securitycurrency = a.id_securitycurrency WHERE tas.id_tenant = ?
          UNION SELECT sdl.* FROM %5$s JOIN security_derived_link sdl ON sdl.id_securitycurrency = o.id_securitycurrency
          UNION SELECT sdl.* FROM security_derived_link sdl WHERE sdl.id_securitycurrency IN (%6$s)""",
      Watchlist.TABNAME, Watchlist.TABNAME_SEC_CUR, Security.TABNAME, ALGO_SECURITY_FROM, ORDER_IMPORT_SECURITY_FROM,
      BENCHMARK_IDS);
  private static String SECURITYSPLIT_SELECT = String.format(
      """
          DISTINCT ss.* FROM %s ss JOIN watchlist_sec_cur ws ON ws.id_securitycurrency = ss.id_securitycurrency JOIN %s w ON w.id_watchlist = ws.id_watchlist
          WHERE w.id_tenant = ? UNION SELECT ss.* FROM %s ss JOIN security s ON ss.id_securitycurrency = s.id_securitycurrency WHERE s.id_tenant_private = ?
          UNION SELECT DISTINCT ss.* FROM %s t JOIN %s ss ON t.id_securitycurrency = ss.id_securitycurrency WHERE t.id_tenant = ?
          UNION SELECT ss.* FROM %6$s JOIN securitysplit ss ON ss.id_securitycurrency = a.id_securitycurrency WHERE tas.id_tenant = ?
          UNION SELECT ss.* FROM %7$s JOIN securitysplit ss ON ss.id_securitycurrency = o.id_securitycurrency""",
      Securitysplit.TABNAME, Watchlist.TABNAME, Securitysplit.TABNAME, Transaction.TABNAME, Securitysplit.TABNAME,
      ALGO_SECURITY_FROM, ORDER_IMPORT_SECURITY_FROM);
  private static String SECURITYSPLIT_DELETE = String.format(
      "ss.* FROM %s s, %s ss WHERE s.id_securitycurrency = ss.id_securitycurrency AND s.id_tenant_private = ?",
      Security.TABNAME, Securitysplit.TABNAME);
  private static String SECURITYCURRENCY_S_SELECT = """
      sc.* FROM watchlist w JOIN watchlist_sec_cur ws ON w.id_watchlist = ws.id_watchlist JOIN securitycurrency sc ON sc.id_securitycurrency = ws.id_securitycurrency
      WHERE w.id_tenant = ? AND sc.dtype = 'S' UNION SELECT sc.* FROM security s JOIN securitycurrency sc ON s.id_securitycurrency = sc.id_securitycurrency WHERE s.id_tenant_private = ?
      UNION SELECT DISTINCT sc.* FROM transaction t JOIN securitycurrency sc ON t.id_securitycurrency = sc.id_securitycurrency WHERE t.id_tenant = ?
      UNION SELECT DISTINCT sc.* FROM watchlist w JOIN watchlist_sec_cur ws ON w.id_watchlist = ws.id_watchlist JOIN security s
      ON s.id_securitycurrency = ws.id_securitycurrency JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency
      JOIN security s1 ON s1.id_securitycurrency = sdl.id_link_securitycurrency JOIN securitycurrency sc ON s1.id_securitycurrency = sc.id_securitycurrency
      WHERE w.id_tenant = ? AND sc.dtype = 'S' UNION SELECT sc.* FROM security s JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency
      JOIN security s1 ON s1.id_securitycurrency = sdl.id_link_securitycurrency JOIN securitycurrency sc ON s1.id_securitycurrency = sc.id_securitycurrency
      WHERE s.id_tenant_private = ? AND sc.dtype = 'S' UNION SELECT DISTINCT sc.* FROM transaction t JOIN security s ON t.id_securitycurrency = s.id_securitycurrency
      JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency JOIN security s1 ON s1.id_securitycurrency = sdl.id_link_securitycurrency
      JOIN securitycurrency sc ON s1.id_securitycurrency = sc.id_securitycurrency WHERE t.id_tenant = ? AND sc.dtype = 'S' UNION SELECT sc.* FROM correlation_set cs
      JOIN correlation_instrument ci ON cs.id_correlation_set = ci.id_correlation_set JOIN securitycurrency sc ON ci.id_securitycurrency = sc.id_securitycurrency WHERE sc.dtype = 'S' AND cs.id_tenant = ?
      UNION SELECT sc.* FROM risk_free_rate_mapping rfm JOIN securitycurrency sc ON sc.id_securitycurrency = rfm.id_securitycurrency WHERE sc.dtype = 'S'
      UNION SELECT sc.* FROM %1$s JOIN securitycurrency sc ON sc.id_securitycurrency = a.id_securitycurrency WHERE tas.id_tenant = ?
      UNION SELECT sc.* FROM %1$s JOIN security_derived_link sdl ON a.id_securitycurrency = sdl.id_securitycurrency
      JOIN securitycurrency sc ON sc.id_securitycurrency = sdl.id_link_securitycurrency WHERE tas.id_tenant = ? AND sc.dtype = 'S'
      UNION SELECT sc.* FROM watchlist_indicator_column wic JOIN securitycurrency sc ON sc.id_securitycurrency = wic.id_benchmark WHERE wic.id_tenant = ? AND sc.dtype = 'S'
      UNION SELECT sc.* FROM securitycurrency sc WHERE sc.dtype = 'S' AND sc.id_securitycurrency IN (%3$s)
      UNION SELECT sc.* FROM security_derived_link sdl JOIN securitycurrency sc ON sc.id_securitycurrency = sdl.id_link_securitycurrency
      WHERE sc.dtype = 'S' AND sdl.id_securitycurrency IN (%3$s)
      UNION SELECT sc.* FROM %2$s JOIN securitycurrency sc ON sc.id_securitycurrency = o.id_securitycurrency
      UNION SELECT sc.* FROM %2$s JOIN security_derived_link sdl ON o.id_securitycurrency = sdl.id_securitycurrency
      JOIN securitycurrency sc ON sc.id_securitycurrency = sdl.id_link_securitycurrency WHERE sc.dtype = 'S'"""
      .formatted(ALGO_SECURITY_FROM, ORDER_IMPORT_SECURITY_FROM, BENCHMARK_IDS);
  private static String SECURITYCURRENCY_DELETE = "FROM securitycurrency WHERE id_securitycurrency = ?";
  private static String PRIVATE_SECURITY_IDS = "SELECT id_securitycurrency FROM security WHERE id_tenant_private = ?";
  private static String PRIVATE_SECURITY_TASK_DELETE = """
      FROM task_data_change WHERE entity = 'Security'
        AND id_entity IN (SELECT id_securitycurrency FROM security WHERE id_tenant_private = ? )""";
  private static String CURRENCYPAIR_SELECT = """
      c1.* FROM currencypair c1, securitycurrency sc, (SELECT DISTINCT s.currency as fromcurrency, e.currency as tocurrency
      FROM tenant e, portfolio p, securitycashaccount sc, transaction t, security s WHERE e.id_tenant = ? AND e.id_tenant = p.id_portfolio
      AND p.id_portfolio = sc.id_portfolio AND sc.id_securitycash_account = t.id_security_account AND t.id_securitycurrency = s.id_securitycurrency) c2
      WHERE c1.from_currency = fromcurrency AND c1.to_currency = tocurrency AND c1.id_securitycurrency = sc.id_securitycurrency
      UNION SELECT DISTINCT c.* FROM tenant e, currencypair c, portfolio p, cashaccount a, securitycashaccount s, securitycurrency sc WHERE e.id_tenant = ?
      AND e.id_tenant = p.id_tenant AND c.from_currency = a.currency AND c.to_currency = e.currency AND p.id_portfolio = s.id_portfolio
      AND a.id_securitycash_account = s.id_securitycash_account AND c.id_securitycurrency = sc.id_securitycurrency UNION SELECT DISTINCT c.*
      FROM currencypair c, transaction t, portfolio p, securitycashaccount sc, cashaccount ca, securitycurrency s WHERE p.id_tenant = ?
      AND p.id_portfolio = sc.id_portfolio AND sc.id_securitycash_account = ca.id_securitycash_account AND t.id_cash_account = ca.id_securitycash_account
      AND t.id_currency_pair = c.id_securitycurrency AND c.id_securitycurrency = s.id_securitycurrency UNION SELECT DISTINCT c.*
      FROM watchlist w JOIN watchlist_sec_cur ws ON w.id_watchlist = ws.id_watchlist JOIN security s ON s.id_securitycurrency = ws.id_securitycurrency
      JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency JOIN currencypair c ON c.id_securitycurrency = sdl.id_link_securitycurrency
      JOIN securitycurrency sc ON c.id_securitycurrency = sc.id_securitycurrency WHERE w.id_tenant = ? AND sc.dtype = 'C'
      UNION SELECT c.* FROM security s JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency
      JOIN currencypair c ON c.id_securitycurrency = sdl.id_link_securitycurrency JOIN securitycurrency sc ON c.id_securitycurrency = sc.id_securitycurrency
      WHERE s.id_tenant_private = ? AND sc.dtype = 'C' UNION SELECT DISTINCT c.* FROM transaction t JOIN security s ON t.id_securitycurrency = s.id_securitycurrency
      JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency JOIN currencypair c ON c.id_securitycurrency = sdl.id_link_securitycurrency
      JOIN securitycurrency sc ON c.id_securitycurrency = sc.id_securitycurrency WHERE t.id_tenant = ? AND sc.dtype = 'C' UNION SELECT c.* FROM watchlist w
      JOIN watchlist_sec_cur ws ON w.id_watchlist = ws.id_watchlist JOIN currencypair c ON c.id_securitycurrency = ws.id_securitycurrency WHERE w.id_tenant = ?
      UNION SELECT cp.* FROM correlation_set cs JOIN correlation_instrument ci ON cs.id_correlation_set = ci.id_correlation_set JOIN currencypair cp
      ON ci.id_securitycurrency = cp.id_securitycurrency WHERE cs.id_tenant = ?
      UNION SELECT c.* FROM %1$s JOIN security_derived_link sdl ON a.id_securitycurrency = sdl.id_securitycurrency
      JOIN currencypair c ON c.id_securitycurrency = sdl.id_link_securitycurrency WHERE tas.id_tenant = ?
      UNION SELECT cp.* FROM watchlist_indicator_column wic JOIN currencypair cp ON cp.id_securitycurrency = wic.id_benchmark WHERE wic.id_tenant = ?
      UNION SELECT cp.* FROM currencypair cp WHERE cp.id_securitycurrency IN (%4$s)
      UNION SELECT cp.* FROM security_derived_link sdl JOIN currencypair cp ON cp.id_securitycurrency = sdl.id_link_securitycurrency
      WHERE sdl.id_securitycurrency IN (%4$s)
      UNION SELECT c.* FROM %2$s JOIN security_derived_link sdl ON o.id_securitycurrency = sdl.id_securitycurrency
      JOIN currencypair c ON c.id_securitycurrency = sdl.id_link_securitycurrency
      UNION SELECT c.* FROM %3$s JOIN currencypair c ON c.id_securitycurrency = oc.id_currency_pair"""
      .formatted(ALGO_SECURITY_FROM, ORDER_IMPORT_SECURITY_FROM, ORDER_CURRENCYPAIR_FROM, BENCHMARK_IDS);
  private static String SECURITYCURRENCY_C_SELECT = """
      sc.* FROM currencypair c1, securitycurrency sc, (SELECT DISTINCT s.currency as fromcurrency, e.currency as tocurrency
      FROM tenant e, portfolio p, securitycashaccount sc, transaction t, security s WHERE e.id_tenant = ? AND e.id_tenant = p.id_portfolio
      AND p.id_portfolio = sc.id_portfolio AND sc.id_securitycash_account = t.id_security_account AND t.id_securitycurrency = s.id_securitycurrency) c2
      WHERE c1.from_currency = fromcurrency AND c1.to_currency = tocurrency AND c1.id_securitycurrency = sc.id_securitycurrency
      UNION SELECT DISTINCT sc.* FROM tenant e, currencypair c, portfolio p, cashaccount a, securitycashaccount s, securitycurrency sc WHERE e.id_tenant = ?
      AND e.id_tenant = p.id_tenant AND c.from_currency = a.currency AND c.to_currency = e.currency AND p.id_portfolio = s.id_portfolio
      AND a.id_securitycash_account = s.id_securitycash_account AND c.id_securitycurrency = sc.id_securitycurrency
      UNION SELECT DISTINCT s.* FROM currencypair c, transaction t, portfolio p, securitycashaccount sc, cashaccount ca, securitycurrency s
      WHERE p.id_tenant = ? AND p.id_portfolio = sc.id_portfolio AND sc.id_securitycash_account = ca.id_securitycash_account
      AND t.id_cash_account = ca.id_securitycash_account AND t.id_currency_pair = c.id_securitycurrency AND c.id_securitycurrency = s.id_securitycurrency
      UNION SELECT DISTINCT sc.* FROM watchlist w JOIN watchlist_sec_cur ws ON w.id_watchlist = ws.id_watchlist JOIN security s
      ON s.id_securitycurrency = ws.id_securitycurrency JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency
      JOIN currencypair c ON c.id_securitycurrency = sdl.id_link_securitycurrency JOIN securitycurrency sc ON c.id_securitycurrency = sc.id_securitycurrency WHERE w.id_tenant = ? AND sc.dtype = 'C'
      UNION SELECT sc.* FROM security s JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency
      JOIN currencypair c ON c.id_securitycurrency = sdl.id_link_securitycurrency JOIN securitycurrency sc ON c.id_securitycurrency = sc.id_securitycurrency
      WHERE s.id_tenant_private = ? AND sc.dtype = 'C' UNION SELECT DISTINCT sc.* FROM transaction t JOIN security s ON t.id_securitycurrency = s.id_securitycurrency
      JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency JOIN currencypair c ON c.id_securitycurrency = sdl.id_link_securitycurrency
      JOIN securitycurrency sc ON c.id_securitycurrency = sc.id_securitycurrency WHERE t.id_tenant = ? AND sc.dtype = 'C' UNION SELECT sc.* FROM watchlist w
      JOIN watchlist_sec_cur ws ON w.id_watchlist = ws.id_watchlist JOIN securitycurrency sc ON sc.id_securitycurrency = ws.id_securitycurrency
      WHERE sc.dtype = 'C' AND w.id_tenant = ? UNION SELECT sc.* FROM correlation_set cs JOIN correlation_instrument ci ON cs.id_correlation_set = ci.id_correlation_set
      JOIN securitycurrency sc ON ci.id_securitycurrency = sc.id_securitycurrency WHERE sc.dtype = 'C' AND cs.id_tenant = ?
      UNION SELECT sc.* FROM %1$s JOIN security_derived_link sdl ON a.id_securitycurrency = sdl.id_securitycurrency
      JOIN currencypair c ON c.id_securitycurrency = sdl.id_link_securitycurrency JOIN securitycurrency sc ON c.id_securitycurrency = sc.id_securitycurrency
      WHERE tas.id_tenant = ?
      UNION SELECT sc.* FROM watchlist_indicator_column wic JOIN securitycurrency sc ON sc.id_securitycurrency = wic.id_benchmark WHERE wic.id_tenant = ? AND sc.dtype = 'C'
      UNION SELECT sc.* FROM securitycurrency sc WHERE sc.dtype = 'C' AND sc.id_securitycurrency IN (%4$s)
      UNION SELECT sc.* FROM security_derived_link sdl JOIN securitycurrency sc ON sc.id_securitycurrency = sdl.id_link_securitycurrency
      WHERE sc.dtype = 'C' AND sdl.id_securitycurrency IN (%4$s)
      UNION SELECT sc.* FROM %2$s JOIN security_derived_link sdl ON o.id_securitycurrency = sdl.id_securitycurrency
      JOIN currencypair c ON c.id_securitycurrency = sdl.id_link_securitycurrency JOIN securitycurrency sc ON c.id_securitycurrency = sc.id_securitycurrency
      UNION SELECT sc.* FROM %3$s JOIN securitycurrency sc ON sc.id_securitycurrency = oc.id_currency_pair"""
      .formatted(ALGO_SECURITY_FROM, ORDER_IMPORT_SECURITY_FROM, ORDER_CURRENCYPAIR_FROM, BENCHMARK_IDS);
  private static String HISTORYQUOTE_SELECT = """
      DISTINCT h.* FROM transaction t JOIN security s ON t.id_securitycurrency = s.id_securitycurrency JOIN historyquote h ON s.id_securitycurrency = h.id_securitycurrency
      WHERE t.id_tenant = ? AND s.active_to_date < now() + interval 1 month
      UNION SELECT DISTINCT h.* FROM transaction t JOIN historyquote h ON h.id_securitycurrency = t.id_currency_pair WHERE t.id_tenant = ?
      UNION SELECT h.* FROM risk_free_rate_mapping rfm JOIN historyquote h ON h.id_securitycurrency = rfm.id_securitycurrency""";
  // Scope mirrors SECURITY_SELECT: every security exported via that query must carry its
  // historyquote_legacy archive — archived rows are irreplaceable once the connector switch
  // is complete, so a narrower scope would silently lose data on export.
  private static String HISTORYQUOTE_LEGACY_SELECT = """
      DISTINCT hl.* FROM watchlist w JOIN watchlist_sec_cur ws ON w.id_watchlist = ws.id_watchlist JOIN security s ON s.id_securitycurrency = ws.id_securitycurrency
      JOIN historyquote_legacy hl ON hl.id_securitycurrency = s.id_securitycurrency WHERE w.id_tenant = ?
      UNION SELECT hl.* FROM security s JOIN historyquote_legacy hl ON hl.id_securitycurrency = s.id_securitycurrency WHERE s.id_tenant_private = ?
      UNION SELECT DISTINCT hl.* FROM transaction t JOIN security s ON t.id_securitycurrency = s.id_securitycurrency
      JOIN historyquote_legacy hl ON hl.id_securitycurrency = s.id_securitycurrency WHERE t.id_tenant = ?
      UNION SELECT DISTINCT hl.* FROM watchlist w JOIN watchlist_sec_cur ws ON w.id_watchlist = ws.id_watchlist JOIN security s ON s.id_securitycurrency = ws.id_securitycurrency
      JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency JOIN security s1 ON s1.id_securitycurrency = sdl.id_link_securitycurrency
      JOIN securitycurrency sc ON s1.id_securitycurrency = sc.id_securitycurrency JOIN historyquote_legacy hl ON hl.id_securitycurrency = s1.id_securitycurrency
      WHERE w.id_tenant = ? AND sc.dtype = 'S'
      UNION SELECT hl.* FROM security s JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency
      JOIN security s1 ON s1.id_securitycurrency = sdl.id_link_securitycurrency JOIN securitycurrency sc ON s1.id_securitycurrency = sc.id_securitycurrency
      JOIN historyquote_legacy hl ON hl.id_securitycurrency = s1.id_securitycurrency WHERE s.id_tenant_private = ? AND sc.dtype = 'S'
      UNION SELECT DISTINCT hl.* FROM transaction t JOIN security s ON t.id_securitycurrency = s.id_securitycurrency
      JOIN security_derived_link sdl ON s.id_securitycurrency = sdl.id_securitycurrency JOIN security s1 ON s1.id_securitycurrency = sdl.id_link_securitycurrency
      JOIN securitycurrency sc ON s1.id_securitycurrency = sc.id_securitycurrency JOIN historyquote_legacy hl ON hl.id_securitycurrency = s1.id_securitycurrency
      WHERE t.id_tenant = ? AND sc.dtype = 'S'
      UNION SELECT hl.* FROM correlation_set cs JOIN correlation_instrument ci ON cs.id_correlation_set = ci.id_correlation_set
      JOIN security s ON ci.id_securitycurrency = s.id_securitycurrency JOIN historyquote_legacy hl ON hl.id_securitycurrency = s.id_securitycurrency
      WHERE cs.id_tenant = ?
      UNION SELECT hl.* FROM risk_free_rate_mapping rfm JOIN historyquote_legacy hl ON hl.id_securitycurrency = rfm.id_securitycurrency
      UNION SELECT hl.* FROM %1$s JOIN historyquote_legacy hl ON hl.id_securitycurrency = a.id_securitycurrency WHERE tas.id_tenant = ?
      UNION SELECT hl.* FROM %1$s JOIN security_derived_link sdl ON a.id_securitycurrency = sdl.id_securitycurrency
      JOIN securitycurrency sc ON sc.id_securitycurrency = sdl.id_link_securitycurrency JOIN historyquote_legacy hl ON hl.id_securitycurrency = sc.id_securitycurrency
      WHERE tas.id_tenant = ? AND sc.dtype = 'S'
      UNION SELECT hl.* FROM watchlist_indicator_column wic JOIN historyquote_legacy hl ON hl.id_securitycurrency = wic.id_benchmark WHERE wic.id_tenant = ?
      UNION SELECT hl.* FROM historyquote_legacy hl WHERE hl.id_securitycurrency IN (%3$s)
      UNION SELECT hl.* FROM security_derived_link sdl JOIN historyquote_legacy hl ON hl.id_securitycurrency = sdl.id_link_securitycurrency
      WHERE sdl.id_securitycurrency IN (%3$s)
      UNION SELECT hl.* FROM %2$s JOIN historyquote_legacy hl ON hl.id_securitycurrency = o.id_securitycurrency
      UNION SELECT hl.* FROM %2$s JOIN security_derived_link sdl ON o.id_securitycurrency = sdl.id_securitycurrency
      JOIN securitycurrency sc ON sc.id_securitycurrency = sdl.id_link_securitycurrency JOIN historyquote_legacy hl ON hl.id_securitycurrency = sc.id_securitycurrency
      WHERE sc.dtype = 'S'"""
      .formatted(ALGO_SECURITY_FROM, ORDER_IMPORT_SECURITY_FROM, BENCHMARK_IDS);
  // Securities referenced by this tenant, including private securities without a transaction. Both bankruptcy
  // markers and sector data depend on this scope. A benchmark alone does not bring its sector data into the dump.
  private static final String TENANT_SECURITY_IDS = """
      SELECT s.id_securitycurrency FROM security s WHERE s.id_tenant_private = ?
      UNION SELECT wsc.id_securitycurrency FROM watchlist w
        JOIN watchlist_sec_cur wsc ON w.id_watchlist = wsc.id_watchlist WHERE w.id_tenant = ?
      UNION SELECT t.id_securitycurrency FROM transaction t WHERE t.id_tenant = ?
      UNION SELECT a.id_securitycurrency FROM %s WHERE tas.id_tenant = ?
      UNION SELECT o.id_securitycurrency FROM %s""".formatted(ALGO_SECURITY_FROM, ORDER_IMPORT_SECURITY_FROM);
  private static final String BANKRUPT_SECURITY_SELECT = """
      bs.* FROM bankrupt_security bs WHERE bs.id_securitycurrency IN (%s)""".formatted(TENANT_SECURITY_IDS);
  private static final String SECURITYCURRENCY_DEFECT_SELECT = """
      d.* FROM securitycurrency_defect d WHERE d.id_securitycurrency IN (%s)""".formatted(TENANT_SECURITY_IDS);
  private static String HISTORYQUOTEPERIOD_SELECT = """
      hp.* FROM historyquote_period hp JOIN security s ON hp.id_securitycurrency = s.id_securitycurrency WHERE s.id_tenant_private = ?
      UNION SELECT DISTINCT hp.* FROM watchlist w JOIN watchlist_sec_cur wsc ON w.id_watchlist = wsc.id_watchlist JOIN historyquote_period hp ON wsc.id_securitycurrency = hp.id_securitycurrency
      WHERE w.id_tenant = ? UNION SELECT DISTINCT hp.* FROM transaction t JOIN historyquote_period hp ON t.id_securitycurrency = hp.id_securitycurrency WHERE t.id_tenant = ?
      UNION SELECT hp.* FROM %1$s JOIN historyquote_period hp ON hp.id_securitycurrency = a.id_securitycurrency WHERE tas.id_tenant = ?
      UNION SELECT hp.* FROM %2$s JOIN historyquote_period hp ON hp.id_securitycurrency = o.id_securitycurrency"""
      .formatted(ALGO_SECURITY_FROM, ORDER_IMPORT_SECURITY_FROM);
  private static String HISTORYQUOTEPERIOD_DELETE = String.format(
      "hp.* FROM %s hp JOIN %s s ON hp.id_securitycurrency = s.id_securitycurrency WHERE s.id_tenant_private = ?",
      HistoryquotePeriod.TABNAME, Security.TABNAME);
  private static String WATCHLIST_SEC_CUR_SELDEL = String.format(
      "ws.* FROM %s w, %s ws WHERE w.id_tenant = ? AND w.id_watchlist = ws.id_watchlist", Watchlist.TABNAME,
      Watchlist.TABNAME_SEC_CUR);
  private static String WATCHLIST_INDICATOR_COLUMN_WATCHLIST_SELDEL = String.format(
      "cw.* FROM %s c, %s cw WHERE c.id_tenant = ? "
          + "AND c.id_watchlist_indicator_column = cw.id_watchlist_indicator_column",
      WatchlistIndicatorColumn.TABNAME, WatchlistIndicatorColumn.TABNAME_WATCHLIST);
  private static String IMPORT_TRANS_FAILED_SELDEL = String.format(
      "f.* FROM %s f INNER JOIN %s p ON f.id_trans_pos = p.id_trans_pos WHERE p.id_tenant = ?",
      ImportTransactionPosFailed.TABNAME, ImportTransactionPos.TABNAME);
  private static String SECURITY_ACTION_APP_MOVE_SELDEL = String.format(
      "m.* FROM %s m INNER JOIN %s a ON m.id_security_action_app = a.id_security_action_app WHERE a.id_tenant = ?",
      SecurityActionApplication.TABNAME_MOVE, SecurityActionApplication.TABNAME);
  private static String UDF_METADATA_SECUIRTY_SELDEL = String.format(
      " ums.* FROM %s ums JOIN %s m ON ums.id_udf_metadata = m.id_udf_metadata WHERE m.id_user = ? AND NOT EXISTS (SELECT 1 FROM udf_metadata_subscription s WHERE s.id_udf_metadata = m.id_udf_metadata)",
      UDFMetadataSecurity.TABNAME, UDFMetadata.TABNAME);
  private static String UDF_METADATA_SECURITY_EXPORT = String.format(
      " ums.* FROM %s ums JOIN %s m ON ums.id_udf_metadata = m.id_udf_metadata WHERE m.id_user = ? OR m.id_user = 0 OR EXISTS (SELECT 1 FROM udf_metadata_subscription s WHERE s.id_udf_metadata = m.id_udf_metadata AND s.id_user = ? )",
      UDFMetadataSecurity.TABNAME, UDFMetadata.TABNAME);
  // The definition is scoped by user, so every placeholder is bound to the user ID; the tenant placeholders of the
  // security query are therefore replaced by a lookup of the user's tenant.
  private static final String TENANT_OF_USER = "(SELECT u.id_tenant FROM user u WHERE u.id_user = ? )";
  // Sector exports bind the user so author references can be masked. Check both membership in the dump and
  // visibility, including for a proxy target and the optional link from an issue to a tradable security.
  private static final String SECTOR_SECURITY_IDS = """
      SELECT s.id_securitycurrency FROM security s
      WHERE (s.id_tenant_private IS NULL OR s.id_tenant_private = %s)
        AND s.id_securitycurrency IN (%s)""".formatted(TENANT_OF_USER,
      TENANT_SECURITY_IDS.replace("?", TENANT_OF_USER));
  private static final String SECTOR_PROFILE_IDS = """
      SELECT p.id_securitycurrency FROM security_sector_profile p
      WHERE p.source IN (%d, %d) AND p.id_securitycurrency IN (%s)""".formatted(SectorSource.MANUAL.getValue(),
      SectorSource.HOLDINGS_FILE.getValue(), SECTOR_SECURITY_IDS);
  private static final String HELD_ISSUE_IDS = """
      SELECT h.id_equity_issue FROM fund_holding h WHERE h.id_securitycurrency IN (%s)""".formatted(SECTOR_PROFILE_IDS);
  // A manual sector, company key or split also travels when the security itself or an automatic composition refers to
  // the issue. The composition stays local, and the next sector load finds the decided issue again by ISIN or listing.
  private static final String EXPORTED_ISSUE_IDS = """
      %s
      UNION SELECT d.id_equity_issue FROM equity_issue d JOIN (%s) s ON s.id_securitycurrency = d.id_securitycurrency
        OR EXISTS (SELECT 1 FROM security_sector_profile p
          WHERE p.id_securitycurrency = s.id_securitycurrency AND p.id_equity_issue = d.id_equity_issue)
        OR EXISTS (SELECT 1 FROM fund_holding h
          WHERE h.id_securitycurrency = s.id_securitycurrency AND h.id_equity_issue = d.id_equity_issue)
      WHERE d.sector_source = %d OR d.company_key_origin IN (%d, %d)""".formatted(HELD_ISSUE_IDS, SECTOR_SECURITY_IDS,
      SectorSource.MANUAL.getValue(), CompanyKeyOrigin.MANUAL.getValue(), CompanyKeyOrigin.MANUAL_SPLIT.getValue());

  private static final String EQUITY_ISSUE_EXPORT = """
      i.id_equity_issue, i.isin, i.name, i.name_source, i.company_key, i.company_key_origin, i.country_code,
      i.country_source, i.country_kind,
      CASE WHEN i.id_securitycurrency IN (%s) THEN i.id_securitycurrency END AS id_securitycurrency,
      i.sector, i.sector_source, i.sector_check, i.sector_as_of, i.classify_due, i.manual_reason,
      CASE WHEN i.manual_id_user = ? THEN i.manual_id_user END AS manual_id_user, i.merge_blocked, i.updated_time
      FROM equity_issue i WHERE i.id_equity_issue IN (%s)""".formatted(SECTOR_SECURITY_IDS, EXPORTED_ISSUE_IDS);
  private static final String EQUITY_ISSUE_LISTING_EXPORT = """
      l.* FROM equity_issue_listing l WHERE l.id_equity_issue IN (%s)""".formatted(EXPORTED_ISSUE_IDS);
  // Retain a manual grouping or split for a held issuer even if its automatic composition stays local.
  private static final String BOND_ISSUER_EXPORT = """
      b.* FROM bond_issuer b WHERE b.id_bond_issuer IN (
        SELECT h.id_bond_issuer FROM fund_bond_holding h JOIN security_sector_profile p
          ON p.id_securitycurrency = h.id_securitycurrency
        JOIN bond_issuer i ON i.id_bond_issuer = h.id_bond_issuer
        WHERE h.id_securitycurrency IN (%1$s)
          AND (p.source IN (%2$d, %3$d) OR i.company_key_origin IN (%4$d, %5$d))
        UNION SELECT c.id_bond_issuer FROM security_sector_config c WHERE c.id_securitycurrency IN (%1$s)
      )""".formatted(SECTOR_SECURITY_IDS, SectorSource.MANUAL.getValue(), SectorSource.HOLDINGS_FILE.getValue(),
      CompanyKeyOrigin.MANUAL.getValue(), CompanyKeyOrigin.MANUAL_SPLIT.getValue());
  private static final String SECTOR_CONFIG_EXPORT = """
      c.id_securitycurrency, c.replication, c.replication_origin, c.aggregate_source,
      CASE WHEN t.id_securitycurrency IS NOT NULL THEN c.id_proxy_securitycurrency END AS id_proxy_securitycurrency,
      CASE WHEN t.id_securitycurrency IS NOT NULL THEN c.proxy_origin END AS proxy_origin,
      c.issuer_source, c.issuer_ref, c.id_bond_issuer,
      CASE WHEN s.id_tenant_private IS NOT NULL THEN c.private_bond_issuer_name END AS private_bond_issuer_name,
      c.identity_stamp, c.needs_confirmation,
      CASE WHEN c.id_user = ? THEN c.id_user END AS id_user, c.updated_time
      FROM security_sector_config c JOIN security s ON s.id_securitycurrency = c.id_securitycurrency
      LEFT JOIN (%1$s) t ON t.id_securitycurrency = c.id_proxy_securitycurrency
      WHERE c.id_securitycurrency IN (%1$s)
        AND (c.replication_origin = %2$d OR c.id_proxy_securitycurrency IS NOT NULL OR c.issuer_ref IS NOT NULL
          OR c.id_bond_issuer IS NOT NULL
          OR (s.id_tenant_private IS NOT NULL AND c.private_bond_issuer_name IS NOT NULL))"""
      .formatted(SECTOR_SECURITY_IDS, DecisionOrigin.ADMIN.getValue());
  // A manual distribution or holdings file has neither a proxy composition nor a direct issue. The load task
  // owns refresh and recomputation requests, which do not travel with a user's decisions.
  private static final String SECTOR_PROFILE_EXPORT = """
      p.id_securitycurrency, p.source, p.composition_kind, p.sector_assignment, p.quality, p.as_of_date,
      p.published_date, p.fetched_time, p.computed_time, p.content_hash, p.raw_weight_sum, p.gross_weight,
      p.equity_weight, p.identified_weight, p.non_equity_weight, p.unresolved_gross_weight, p.unidentified_gross_weight,
      p.source_version,
      p.manual_reason, CASE WHEN p.manual_id_user = ? THEN p.manual_id_user END AS manual_id_user
      FROM security_sector_profile p WHERE p.id_securitycurrency IN (%s)""".formatted(SECTOR_PROFILE_IDS);
  private static final String FUND_HOLDING_EXPORT = """
      h.* FROM fund_holding h WHERE h.id_securitycurrency IN (%s)""".formatted(SECTOR_PROFILE_IDS);
  private static final String FUND_BOND_HOLDING_EXPORT = """
      h.* FROM fund_bond_holding h WHERE h.id_securitycurrency IN (%s)""".formatted(SECTOR_PROFILE_IDS);
  private static final String SECTOR_WEIGHT_EXPORT = """
      w.* FROM security_sector_weight w WHERE w.id_securitycurrency IN (%s)""".formatted(SECTOR_PROFILE_IDS);
  private static final String COMMODITY_WEIGHT_EXPORT = """
      w.* FROM security_commodity_weight w WHERE w.id_securitycurrency IN (%s)""".formatted(SECTOR_PROFILE_IDS);

  // Only the cells of securities the dump carries. A shared field is filled for the securities of every subscriber, and
  // a cell whose security is missing would be a dangling reference in the restored database.
  private static String UDF_DATA_FILL_EXPORT = """
       f.* FROM udf_data_fill f JOIN udf_metadata m ON f.id_udf_metadata = m.id_udf_metadata
      WHERE (m.id_user = ? OR EXISTS (SELECT 1 FROM udf_metadata_subscription s WHERE s.id_udf_metadata = m.id_udf_metadata AND s.id_user = ? ))
      AND f.id_entity IN (SELECT x.id_securitycurrency FROM (SELECT %s) x)"""
      .formatted(SECURITY_SELECT.replace("?", TENANT_OF_USER));
  private static String UDF_DATA_FILL_DELETE = " f.* FROM udf_data_fill f JOIN udf_metadata m ON f.id_udf_metadata = m.id_udf_metadata WHERE m.id_user = ? AND NOT EXISTS (SELECT 1 FROM udf_metadata_subscription s WHERE s.id_udf_metadata = m.id_udf_metadata)";
  private static String SECACCOUNT_TRADING_PERIOD_SELDEL = String.format(
      "stp.* FROM %s stp JOIN %s sc ON stp.id_securitycash_account = sc.id_securitycash_account WHERE sc.id_tenant = ?",
      SecaccountTradingPeriod.TABNAME, Securitycashaccount.TABNAME);
  private static String STANDING_ORDER_CASHACCOUNT_SELDEL = String.format(
      "soc.* FROM %s soc JOIN %s so ON soc.id_standing_order = so.id_standing_order WHERE so.id_tenant = ?",
      StandingOrderCashaccount.TABNAME, StandingOrder.TABNAME);
  private static String STANDING_ORDER_SECURITY_SELDEL = String.format(
      "sos.* FROM %s sos JOIN %s so ON sos.id_standing_order = so.id_standing_order WHERE so.id_tenant = ?",
      StandingOrderSecurity.TABNAME, StandingOrder.TABNAME);
  private static String STANDING_ORDER_FAILURE_SELDEL = String.format(
      "sof.* FROM %s sof JOIN %s so ON sof.id_standing_order = so.id_standing_order WHERE so.id_tenant = ?",
      StandingOrderFailure.TABNAME, StandingOrder.TABNAME);
  // GTNet security import positions carry no id_tenant; they are scoped to the tenant through their
  // parent header. Select/delete by joining the header so the position rows of the tenant are matched.
  private static String GT_NET_SECURITY_IMP_POS_SELDEL = String.format(
      "p.* FROM %s p JOIN %s h ON p.id_gt_net_security_imp_head = h.id_gt_net_security_imp_head WHERE h.id_tenant = ?",
      GTNetSecurityImpPos.TABNAME, GTNetSecurityImpHead.TABNAME);
  private static String TRANSACTION_NULL_SECURITY_ACTION_APP = "UPDATE transaction SET id_security_action_app = NULL WHERE id_tenant = ? AND id_security_action_app IS NOT NULL";
  private static String TRANSACTION_NULL_SECURITY_TRANSFER = "UPDATE transaction SET id_security_transfer = NULL WHERE id_tenant = ? AND id_security_transfer IS NOT NULL";
  // Shared reference data. Base sets (id_extends_rule_set IS NULL) must be inserted before the
  // deviation sets that extend them, so the self-referencing FK holds on re-import.
  private static String TRADING_CALENDAR_RULE_SET_SELECT = String.format(
      "* FROM %s ORDER BY (id_extends_rule_set IS NOT NULL), id_trading_calendar_rule_set",
      TradingCalendarRuleSet.TABNAME);

  /*
   * The order should only be changed carefully. Otherwise, the foreign key relationships can lead to errors.
   */
  public static ExportDefinition[] exportDefinitions = new ExportDefinition[] {
      // Export -> it runs with the first element
      // Delete it runs backwards
      new ExportDefinition(ImportTransactionPlatform.TABNAME, TENANT_USER.NONE, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.CHANGE_USER_ID_FOR_CREATED_BY),
      new ExportDefinition(ImportTransactionTemplate.TABNAME, TENANT_USER.NONE, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.CHANGE_USER_ID_FOR_CREATED_BY),
      new ExportDefinition(TradingPlatformPlan.TABNAME, TENANT_USER.NONE, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.CHANGE_USER_ID_FOR_CREATED_BY),
      // MIC reference data — must be exported before stockexchange (FK dependency)
      new ExportDefinition(StockexchangeMic.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(MicProviderMap.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      // Trading-calendar rule sets — shared reference data referenced by
      // stockexchange.id_trading_calendar_rule_set, so it must be exported before Stockexchange.
      new ExportDefinition(TradingCalendarRuleSet.TABNAME, TENANT_USER.NONE, TRADING_CALENDAR_RULE_SET_SELECT,
          ExportDefinition.EXPORT_USE | ExportDefinition.CHANGE_USER_ID_FOR_CREATED_BY),
      // Stock exchange is fully exported but data owner must be changed too user
      new ExportDefinition(Stockexchange.TABNAME, TENANT_USER.NONE, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.CHANGE_USER_ID_FOR_CREATED_BY),
      // Asset classes is fully exported but data owner must be changed too user
      new ExportDefinition(Assetclass.TABNAME, TENANT_USER.NONE, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.CHANGE_USER_ID_FOR_CREATED_BY),
      // Shared company/issuer logo catalog — exported before security so security.id_instrument_logo FKs hold on
      // re-import; on account deletion rows stay shared and created_by is reassigned to the system user.
      new ExportDefinition(InstrumentLogo.TABNAME, TENANT_USER.NONE, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.CHANGE_USER_ID_FOR_CREATED_BY),
      new ExportDefinition(SecurityAction.TABNAME, TENANT_USER.NONE, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.CHANGE_USER_ID_FOR_CREATED_BY),
      // Targets of a spin-off; no created_by, deleted with their action by the cascade
      new ExportDefinition(SecurityActionAllotment.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(TaxCountry.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(TaxYear.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      // Official exchange rates of the Kursliste, including a manually entered override — a child of tax_year
      new ExportDefinition(IctaxExchangeRate.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(TaxUpload.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(IctaxSecurityTaxData.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(IctaxPayment.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      // Generic connector definitions — fully exported, data owner changed to user
      new ExportDefinition(GenericConnectorDef.TABNAME, TENANT_USER.NONE, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.CHANGE_USER_ID_FOR_CREATED_BY),
      new ExportDefinition(GenericConnectorEndpoint.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(GenericConnectorFieldMapping.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(GenericConnectorHttpHeader.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),

      new ExportDefinition(Portfolio.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(Securitycashaccount.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(Cashaccount.TABNAME, TENANT_USER.NONE, CASHACCOUNT_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(SecaccountTradingPeriod.TABNAME, TENANT_USER.NONE, SECACCOUNT_TRADING_PERIOD_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(Securityaccount.TABNAME, TENANT_USER.ID_TENANT, SECURITYACCOUNT_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(Securitycurrency.TABNAME, TENANT_USER.ID_TENANT, SECURITYCURRENCY_C_SELECT,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(Securitycurrency.TABNAME, TENANT_USER.ID_TENANT, SECURITYCURRENCY_S_SELECT,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(Securitycurrency.TABNAME, TENANT_USER.ID_TENANT, SECURITYCURRENCY_DELETE,
          ExportDefinition.DELETE_USE | ExportDefinition.CHANGE_USER_ID_FOR_CREATED_BY, PRIVATE_SECURITY_IDS),
      new ExportDefinition(Security.TABNAME, TENANT_USER.ID_TENANT, SECURITY_DELETE, ExportDefinition.DELETE_USE),
      new ExportDefinition(Security.TABNAME, TENANT_USER.ID_TENANT, SECURITY_SELECT, ExportDefinition.EXPORT_USE),
      // Private compositions follow the security on deletion. Issues and their listings can be shared by many funds.
      new ExportDefinition(EquityIssue.TABNAME, TENANT_USER.ID_USER, EQUITY_ISSUE_EXPORT, ExportDefinition.EXPORT_USE),
      new ExportDefinition(EquityIssueListing.TABNAME, TENANT_USER.ID_USER, EQUITY_ISSUE_LISTING_EXPORT,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(BondIssuer.TABNAME, TENANT_USER.ID_USER, BOND_ISSUER_EXPORT, ExportDefinition.EXPORT_USE),
      new ExportDefinition(SecuritySectorConfig.TABNAME, TENANT_USER.ID_USER, SECTOR_CONFIG_EXPORT,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(SecuritySectorProfile.TABNAME, TENANT_USER.ID_USER, SECTOR_PROFILE_EXPORT,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(FundHolding.TABNAME, TENANT_USER.ID_USER, FUND_HOLDING_EXPORT, ExportDefinition.EXPORT_USE),
      new ExportDefinition(FundBondHolding.TABNAME, TENANT_USER.ID_USER, FUND_BOND_HOLDING_EXPORT,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(SecuritySectorWeight.TABNAME, TENANT_USER.ID_USER, SECTOR_WEIGHT_EXPORT,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(SecurityCommodityWeight.TABNAME, TENANT_USER.ID_USER, COMMODITY_WEIGHT_EXPORT,
          ExportDefinition.EXPORT_USE),
      // Instruments without further price data — shared reference data. Never deleted with an account: the marker is
      // what keeps the history of an instrument complete for everybody else holding it, so only its creator is
      // reassigned to the system user.
      new ExportDefinition(BankruptSecurity.TABNAME, TENANT_USER.NONE, BANKRUPT_SECURITY_SELECT,
          ExportDefinition.EXPORT_USE | ExportDefinition.CHANGE_USER_ID_FOR_CREATED_BY),
      // Stored defects of the exported securities. Rows of private securities go with them through ON DELETE CASCADE,
      // rows of public ones describe the instrument and stay.
      new ExportDefinition(SecuritycurrencyDefect.TABNAME, TENANT_USER.NONE, SECURITYCURRENCY_DEFECT_SELECT,
          ExportDefinition.EXPORT_USE),
      // Risk-free rate mapping — shared reference data; the FK-referenced FRED synthetic
      // securitycurrency/security/historyquote rows are pulled in via UNION clauses above.
      new ExportDefinition(RiskFreeRateMapping.TABNAME, TENANT_USER.NONE, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.CHANGE_USER_ID_FOR_CREATED_BY),
      new ExportDefinition(SecurityDerivedLink.TABNAME, TENANT_USER.ID_TENANT, SECURITY_DERIVED_LINK,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(Securitysplit.TABNAME, TENANT_USER.ID_TENANT, SECURITYSPLIT_SELECT,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(Securitysplit.TABNAME, TENANT_USER.ID_TENANT, SECURITYSPLIT_DELETE,
          ExportDefinition.DELETE_USE),
      new ExportDefinition(Dividend.TABNAME, TENANT_USER.ID_TENANT, DIVIDEND_SELECT, ExportDefinition.EXPORT_USE),
      new ExportDefinition(Dividend.TABNAME, TENANT_USER.ID_TENANT, DIVIDEND_DELETE, ExportDefinition.DELETE_USE),
      new ExportDefinition(HistoryquotePeriod.TABNAME, TENANT_USER.ID_TENANT, HISTORYQUOTEPERIOD_SELECT,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(HistoryquotePeriod.TABNAME, TENANT_USER.ID_TENANT, HISTORYQUOTEPERIOD_DELETE,
          ExportDefinition.DELETE_USE),
      new ExportDefinition(Currencypair.TABNAME, TENANT_USER.NONE, CURRENCYPAIR_SELECT, ExportDefinition.EXPORT_USE),
      new ExportDefinition(Historyquote.TABNAME, TENANT_USER.NONE, HISTORYQUOTE_SELECT, ExportDefinition.EXPORT_USE),
      new ExportDefinition(HistoryquoteLegacy.TABNAME, TENANT_USER.ID_TENANT, HISTORYQUOTE_LEGACY_SELECT,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(Watchlist.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(WatchlistIndicatorColumn.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(WatchlistIndicatorColumn.TABNAME_WATCHLIST, TENANT_USER.NONE,
          WATCHLIST_INDICATOR_COLUMN_WATCHLIST_SELDEL, ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(Watchlist.TABNAME_SEC_CUR, TENANT_USER.NONE, WATCHLIST_SEC_CUR_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      // Standing orders — child tables before parent for delete (array runs backwards on delete)
      new ExportDefinition(StandingOrderCashaccount.TABNAME, TENANT_USER.NONE, STANDING_ORDER_CASHACCOUNT_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(StandingOrderSecurity.TABNAME, TENANT_USER.NONE, STANDING_ORDER_SECURITY_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(StandingOrderFailure.TABNAME, TENANT_USER.NONE, STANDING_ORDER_FAILURE_SELDEL,
          ExportDefinition.DELETE_USE),
      new ExportDefinition(StandingOrder.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(Transaction.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      // SecurityTransfer and SecurityActionApplication — tenant-scoped with circular FK to transaction
      new ExportDefinition(SecurityTransfer.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(SecurityActionApplication.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(SecurityActionApplication.TABNAME_MOVE, TENANT_USER.NONE, SECURITY_ACTION_APP_MOVE_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition("tax_security_year_config", TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      // Per-tenant ICTax taxable-income overrides — references securitycurrency, so exported after it.
      new ExportDefinition(TaxYearCorrection.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      // Break circular FK: NULL out transaction references before deleting
      new ExportDefinition(Transaction.TABNAME, TENANT_USER.ID_TENANT, TRANSACTION_NULL_SECURITY_TRANSFER,
          ExportDefinition.DELETE_USE),
      new ExportDefinition(Transaction.TABNAME, TENANT_USER.ID_TENANT, TRANSACTION_NULL_SECURITY_ACTION_APP,
          ExportDefinition.DELETE_USE),
      new ExportDefinition(ImportTransactionHead.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(ImportTransactionPos.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(ImportTransactionPosFailed.TABNAME, TENANT_USER.NONE, IMPORT_TRANS_FAILED_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),

      // GTNet security import sets — header is tenant-scoped and has a RESTRICT FK to tenant, so it
      // must be deleted before the tenant row. Header before positions: export runs forward (parent
      // first for import FK integrity), delete runs backwards (positions first, then header).
      new ExportDefinition(GTNetSecurityImpHead.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(GTNetSecurityImpPos.TABNAME, TENANT_USER.NONE, GT_NET_SECURITY_IMP_POS_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),

      new ExportDefinition(CorrelationSet.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(CorrelationSet.TABNAME_CORRELATION_INSTRUMENT, TENANT_USER.NONE,
          CORRELATION_INSTRUMENT_SELDEL, ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      // Trading and non-trading days of the instance — shared reference data, exported whole, never deleted
      new ExportDefinition(TradingDaysPlus.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(TradingDaysMinus.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      // User defined fields for security — split for export (includes id_user=0) vs delete (user only)
      new ExportDefinition(UDFMetadataSecurity.TABNAME, TENANT_USER.ID_USER, UDF_METADATA_SECURITY_EXPORT,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(UDFMetadataSecurity.TABNAME, TENANT_USER.ID_USER, UDF_METADATA_SECUIRTY_SELDEL,
          ExportDefinition.DELETE_USE),
      // Provenance of the automatically filled cells, scoped through the owner of the field and limited to the exported
      // securities. All states are exported, so that a re-imported tenant keeps its automatic values and locks;
      // securities are shared and survive the user, hence the explicit delete.
      new ExportDefinition(UDFDataFill.TABNAME, TENANT_USER.ID_USER, UDF_DATA_FILL_EXPORT, ExportDefinition.EXPORT_USE),
      new ExportDefinition(UDFDataFill.TABNAME, TENANT_USER.ID_USER, UDF_DATA_FILL_DELETE, ExportDefinition.DELETE_USE),
      // Chart drawings of the user. No foreign key to the instrument, so the position only has to precede the user row,
      // which the library array deletes after this one; the RESTRICT key to user makes the explicit delete mandatory.
      new ExportDefinition(UserChartShape.TABNAME, TENANT_USER.ID_USER, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      // Operational log of the language model requests: deleted with the account, never exported.
      new ExportDefinition(AIRequestLog.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      new ExportDefinition(grafioschtrader.entities.TenantAIProvider.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.DELETE_USE),

      // The algo hierarchy and its strategies are user configuration and belong in a personal export. Forward order is
      // parent before child, so a re-import holds; the backward pass of the deletion sees the children first.
      // Signals and delivery snapshots are delete-only: importing them could replay historical notifications.
      // Crossing state is derived and cascades away with its strategy.
      new ExportDefinition(AlgoMessageAlert.TABNAME, TENANT_USER.ID_TENANT, null, ExportDefinition.DELETE_USE),
      new ExportDefinition(AlgoTopAssetSecurity.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(AlgoTop.TABNAME, TENANT_USER.ID_TENANT, ALGO_TOP_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(AlgoAssetclassSecurity.TABNAME, TENANT_USER.ID_TENANT, ALGO_ASSETCLASS_SECURITY_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(AlgoAssetclass.TABNAME, TENANT_USER.ID_TENANT, ALGO_ASSETCLASS_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(AlgoSecurity.TABNAME, TENANT_USER.ID_TENANT, ALGO_SECURITY_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(AlgoRuleStrategy.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(AlgoStrategy.TABNAME, TENANT_USER.ID_TENANT, ALGO_STRATEGY_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(AlgoAlertEvaluationState.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      // Runtime decisions and execution state are included in personal exports and account deletion.
      new ExportDefinition(AlgoRecommendation.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(grafioschtrader.entities.AlgoExecutionState.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(AlgoRuleStrategy.ALGO_RULE_STRATEGY_PARAM, TENANT_USER.ID_TENANT,
          ALGO_RULE_STRATEGY_PARAM_SELDEL, ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),

      // A historical replay and its audit trail belong to the simulation environment, which is a tenant of its own.
      // Deleting that environment therefore removes them through this array, in the backward pass that sees the event
      // log before the result it references. They are delete-only: both are pure system output of a simulation, which
      // the target instance restores by running the simulation again.
      new ExportDefinition(AlgoSimulationResult.TABNAME, TENANT_USER.ID_TENANT, null, ExportDefinition.DELETE_USE),
      new ExportDefinition(AlgoEventLog.TABNAME, TENANT_USER.ID_TENANT, null, ExportDefinition.DELETE_USE),
      // The backward deletion pass removes pending work while private instrument ownership is still available.
      // Shared instrument tasks remain valid, regardless of which tenant context originally submitted them.
      new ExportDefinition("task_data_change", TENANT_USER.ID_TENANT, PRIVATE_SECURITY_TASK_DELETE,
          ExportDefinition.DELETE_USE)

  };

}
