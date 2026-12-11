package grafioschtrader.mcp;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import grafioschtrader.mcp.McpToolExecutor.RowCount;
import grafioschtrader.service.AlgoAlarmDeliveryService.NotificationPreview;
import grafioschtrader.reportviews.performance.BenchmarkMetrics;
import grafioschtrader.reportviews.performance.BenchmarkNotice;
import grafioschtrader.reportviews.performance.PerformancePeriodMetrics;
import grafioschtrader.reportviews.performance.ShadowPortfolioResult;

/**
 * The compact answers of the reading tools. The tools never hand out the report objects themselves: those carry
 * entities, notes and internal fields, and their shape is made for the user interface. Amounts are the rounded values
 * of the reports and come with their currency; ids are included so that a follow-up call can go into detail.
 *
 * <p>
 * Every text - names of instruments, accounts and portfolios - is a JSON value limited to 100 characters. Notes of
 * transactions and accounts, values of user-defined fields and GTNet texts are never part of an answer. Only the texts
 * of the documentation are longer.
 * </p>
 */
public final class McpToolResults {

  private McpToolResults() {
  }

  /** Paging state of a list answer. {@code nextOffset} is null on the last page. */
  public record Page(int totalCount, int offset, int limit, Integer nextOffset, String orderBy) {
  }

  // ---------------------------------------------------------------------------------------------------------------
  // list_portfolios
  // ---------------------------------------------------------------------------------------------------------------

  public record PortfolioList(String tenantCurrency, List<PortfolioItem> portfolios) implements RowCount {
    @Override
    public int rowCount() {
      return portfolios.size();
    }
  }

  public record PortfolioItem(Integer idPortfolio, String name, String currency,
      List<SecurityaccountItem> securityaccounts, List<CashaccountItem> cashaccounts) {
  }

  public record SecurityaccountItem(Integer idSecurityaccount, String name) {
  }

  public record CashaccountItem(Integer idCashaccount, String name, String currency) {
  }

  // ---------------------------------------------------------------------------------------------------------------
  // account_summary
  // ---------------------------------------------------------------------------------------------------------------

  public record AccountSummary(LocalDate asOfDate, String timeZone, String mainCurrency, String groupBy,
      AccountTotals totals, List<AccountGroup> groups, boolean valuationComplete, List<String> missingExchangeRates)
      implements RowCount {
    @Override
    public int rowCount() {
      return groups.stream().mapToInt(g -> g.accounts().size()).sum();
    }
  }

  public record AccountTotals(double valueMC, double cashBalanceMC, double valueSecuritiesMC,
      double gainLossSecuritiesMC, double gainLossCurrencyMC, double accountFeesMC, double accountInterestMC,
      double externalCashTransferMC, double cashTransferMC) {
  }

  public record AccountGroup(String groupName, String currency, AccountTotals totals, List<AccountRow> accounts) {
  }

  public record AccountRow(Integer idCashaccount, String name, String currency, double cashBalance,
      double cashBalanceMC, double valueSecuritiesMC, double gainLossSecuritiesMC, double gainLossCurrencyMC,
      double valueMC) {
  }

  // ---------------------------------------------------------------------------------------------------------------
  // holdings
  // ---------------------------------------------------------------------------------------------------------------

  public record Holdings(LocalDate asOfDate, String timeZone, String mainCurrency, String groupBy, Integer idPortfolio,
      boolean includeClosedPositions, HoldingTotals totalsOfAllPositions, List<HoldingGroup> groupTotals,
      List<HoldingRow> positions, Page page) implements RowCount {
    @Override
    public int rowCount() {
      return positions.size();
    }
  }

  public record HoldingTotals(double valueMC, double gainLossSecurityMC, double gainLossCurrencyMC,
      boolean valuationComplete) {
  }

  public record HoldingGroup(String group, String groupLabel, int positionCount, double valueMC,
      double gainLossSecurityMC, double gainLossCurrencyMC, Double shareOfTotalPercentage, boolean valuationComplete) {
  }

  public record HoldingRow(Integer idSecuritycurrency, String name, String isin, String currency, String group,
      double units, Double closePrice, LocalDate closeDate, String closePriceOrigin, boolean priceMissing,
      double valueSecurity, double valueMC, double gainLossSecurity, double gainLossSecurityMC,
      double gainLossCurrencyMC, Double shareOfTotalPercentage, List<String> costBasisMethods,
      double realizedGainLossSecurityMC, double incomeGainLossSecurityMC, double unrealizedGainLossSecurityMC) {
  }

  // ---------------------------------------------------------------------------------------------------------------
  // period_performance
  // ---------------------------------------------------------------------------------------------------------------

  public record PeriodPerformance(LocalDate dateFrom, LocalDate dateTo, String timeZone, String mainCurrency,
      Integer idPortfolio, String periodSplit, PeriodTotals firstDay, PeriodTotals lastDay, PeriodTotals difference,
      PerformancePeriodMetrics metrics, PeriodBenchmark benchmark, List<PeriodWindowRow> periods)
      implements RowCount {
    @Override
    public int rowCount() {
      return periods.size();
    }
  }

  public record PeriodTotals(LocalDate date, double totalBalanceMC, double cashBalanceMC, double securitiesMC,
      double externalCashTransferMC, double gainMC, double marginCloseGainMC, double totalGainMC,
      double dividendRealMC, double interestCashaccountRealMC, double feeRealMC, double accumulateReduceMC) {
  }

  public record PeriodWindowRow(LocalDate startDate, LocalDate endDate, Double gainPeriodMC, Double twrPercent,
      Double benchmarkTwrPercent, Double excessTwrPercent) {
  }

  /**
   * Comparison with the benchmark, without the daily chart points. Both returns are linked over the same days; the
   * difference is in percentage points.
   */
  public record PeriodBenchmark(Integer idSecuritycurrency, String name, String currency, String source,
      String mainCurrency, String fxPair, String returnBasis, LocalDate effectiveFrom, LocalDate effectiveTo,
      List<BenchmarkNotice> notices, BenchmarkMetrics metrics, ShadowPortfolioResult shadow) {
  }

  // ---------------------------------------------------------------------------------------------------------------
  // dividends
  // ---------------------------------------------------------------------------------------------------------------

  public record Dividends(String mainCurrency, Integer yearFrom, Integer yearTo, List<Integer> idsSecurityaccount,
      List<Integer> idsCashaccount, List<DividendYear> years, List<DividendAssetclass> byAssetclass,
      DividendTotals totalsOfSelectedYears) implements RowCount {
    @Override
    public int rowCount() {
      return years.size();
    }
  }

  public record DividendYear(int year, double dividendNetMC, double dividendTaxMC, double interestNetMC,
      double interestTaxMC, double cashInterestMC, double financeCostCfdMC, double financeCostForexMC, double feeMC,
      double netIncomeMC, double[] netIncomeMonthMC, double[] taxMonthMC) {
  }

  public record DividendAssetclass(int year, int idAssetclass, String category, String subCategory, double netMC,
      double taxMC) {
  }

  public record DividendTotals(double dividendNetMC, double dividendTaxMC, double interestNetMC, double cashInterestMC,
      double feeMC, double netIncomeMC) {
  }

  // ---------------------------------------------------------------------------------------------------------------
  // security_transactions
  // ---------------------------------------------------------------------------------------------------------------

  public record SecurityTransactions(LocalDate untilDate, String timeZone, String mainCurrency,
      InstrumentItem security, SecurityPositionSummaryRow positionSummary, List<SecurityTransactionRow> transactions,
      Page page) implements RowCount {
    @Override
    public int rowCount() {
      return transactions.size();
    }
  }

  public record SecurityPositionSummaryRow(double units, Double closePrice, LocalDate closeDate, boolean priceMissing,
      double valueSecurity, double valueMC, double gainLossSecurity, double gainLossSecurityMC,
      double gainLossCurrencyMC, double transactionCost, double taxCost, List<String> costBasisMethods,
      double realizedGainLossSecurity, double incomeGainLossSecurity, double unrealizedGainLossSecurity) {
  }

  public record SecurityTransactionRow(Integer idTransaction, LocalDateTime transactionTime, String transactionType,
      Double units, Double quotation, Double cashaccountAmount, String cashaccountCurrency, Double currencyExRate,
      Double transactionCost, Double taxCost, Integer idSecurityaccount, Integer idCashaccount,
      Double transactionGainLoss, Double transactionGainLossMC, Double transactionGainLossCurrencyMC,
      String costBasisMethod, Boolean costBasisIncomplete, List<ConsumedLot> consumedLots) {
  }

  /**
   * A purchase a FIFO or LIFO sale consumed, in whole or in part.
   *
   * @param idTransaction   the purchase
   * @param transactionTime when it was bought
   * @param units           units taken from it, on the split basis of the report
   * @param cost            cost assigned to these units in the currency of the security
   * @param exchangeRate    rate to the main currency on the day of the purchase, null in the main currency
   */
  public record ConsumedLot(Integer idTransaction, LocalDateTime transactionTime, double units, double cost,
      Double exchangeRate) {
  }

  // ---------------------------------------------------------------------------------------------------------------
  // cashaccount_transactions
  // ---------------------------------------------------------------------------------------------------------------

  public record CashaccountTransactions(Integer idCashaccount, String name, String currency, int year,
      List<String> transactionTypes, double sumOfSelection, List<CashaccountTransactionRow> transactions, Page page)
      implements RowCount {
    @Override
    public int rowCount() {
      return transactions.size();
    }
  }

  public record CashaccountTransactionRow(Integer idTransaction, LocalDateTime transactionTime,
      String transactionType, double cashaccountAmount, double runningSumOfSelection, Integer idSecuritycurrency,
      String securityName, Integer idSecurityaccount, Integer connectedIdTransaction) {
  }

  // ---------------------------------------------------------------------------------------------------------------
  // find_instrument
  // ---------------------------------------------------------------------------------------------------------------

  public record InstrumentItem(Integer idSecuritycurrency, String name, String isin, String tickerSymbol,
      String currency, String stockexchangeMic, String assetclassCategory, LocalDate activeToDate,
      boolean privateOfTenant) {
  }

  public record CurrencypairItem(Integer idSecuritycurrency, String fromCurrency, String toCurrency) {
  }

  public record InstrumentSearch(String kind, String text, List<InstrumentItem> securities,
      List<CurrencypairItem> currencypairs, boolean moreAvailable, String hint) implements RowCount {
    @Override
    public int rowCount() {
      return securities.size() + currencypairs.size();
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Alerts
  // ---------------------------------------------------------------------------------------------------------------

  /**
   * What every alert result carries, unwrapped into the result of each tool.
   *
   * @param idAlgoStrategy the id of the alert, for delete_alert
   * @param type           price, position or price_change
   * @param alertEnabled   whether the alert produces notifications
   * @param notifyOnce     whether the alert switches itself off after its first notification
   * @param notifiedOnceAt UTC time of the notification with which it switched itself off, otherwise null
   * @param security       the instrument
   * @param lastPrice      the last price, null without one
   * @param lastPriceTime  the time of the last price, null without one
   * @param intradayPrices whether the price is updated during the day
   */
  public record AlertState(Integer idAlgoStrategy, String type, boolean alertEnabled, boolean notifyOnce,
      LocalDateTime notifiedOnceAt, InstrumentItem security, Double lastPrice, LocalDateTime lastPriceTime,
      boolean intradayPrices) {
  }

  /** The outcome of a create tool: whether it created, found or reactivated the alert, and where it would notify. */
  public record AlertOutcome(boolean created, boolean reactivated, NotificationPreview notification) {
  }

  /** Result of a create tool; the fields of the other alert types are absent. */
  public sealed interface Alert permits PriceAlert, PositionAlert, PriceChangeAlert {
  }

  public record PriceAlert(@JsonUnwrapped AlertState alert, @JsonUnwrapped AlertOutcome outcome, Double lowerValue,
      Double upperValue, Double baselinePrice, boolean alreadyBeyond) implements Alert {
  }

  public record PositionAlert(@JsonUnwrapped AlertState alert, @JsonUnwrapped AlertOutcome outcome,
      Integer gainPercentage, Integer losePercentage, Double currentGainLossPercent, boolean alreadyReached,
      boolean shortPosition) implements Alert {
  }

  public record PriceChangeAlert(@JsonUnwrapped AlertState alert, @JsonUnwrapped AlertOutcome outcome, int days,
      Integer gainPercentage, Integer losePercentage, LocalDate referenceDate, Double referenceClose,
      Double currentChangePercent, boolean alreadyReached) implements Alert {
  }

  /**
   * One alert of list_alerts with every parameter its model holds; a parameter the type does not know is absent.
   * {@code alreadyBeyond} exists for the price alert only.
   */
  public record AlertItem(@JsonUnwrapped AlertState alert, @JsonInclude(JsonInclude.Include.NON_NULL) Double lowerValue,
      @JsonInclude(JsonInclude.Include.NON_NULL) Double upperValue,
      @JsonInclude(JsonInclude.Include.NON_NULL) Integer gainPercentage,
      @JsonInclude(JsonInclude.Include.NON_NULL) Integer losePercentage,
      @JsonInclude(JsonInclude.Include.NON_NULL) Integer days,
      @JsonInclude(JsonInclude.Include.NON_NULL) Boolean alreadyBeyond) {
  }

  public record AlertList(List<AlertItem> alerts, Page page) implements RowCount {
    @Override
    public int rowCount() {
      return alerts.size();
    }
  }

  public record AlertDeleted(boolean deleted, Integer idAlgoStrategy) {
  }

  // ---------------------------------------------------------------------------------------------------------------
  // search_help, read_help
  // ---------------------------------------------------------------------------------------------------------------

  /** {@code gtVersion} is the release of this instance, {@code indexGenerated} the build time of the manual. */
  public record HelpSearch(String query, String language, String gtVersion, String indexGenerated, List<HelpHit> hits)
      implements RowCount {
    @Override
    public int rowCount() {
      return hits.size();
    }
  }

  /** A section of a page; {@code section} is null for the text before the first heading, {@code date} for the wiki. */
  public record HelpHit(String title, String section, List<String> path, String url, String source, String date,
      String text, boolean truncated) {
  }

  /** A page or a part of it; {@code nextOffset} is null on the last part. */
  public record HelpPage(String title, List<String> path, String url, String source, String language, String date,
      String gtVersion, String text, Integer nextOffset) implements RowCount {
    @Override
    public int rowCount() {
      return 1;
    }
  }
}
