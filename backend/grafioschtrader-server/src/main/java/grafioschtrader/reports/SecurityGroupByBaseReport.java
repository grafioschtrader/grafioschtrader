package grafioschtrader.reports;

import java.lang.reflect.InvocationTargetException;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.commons.beanutils.PropertyUtils;

import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Tenant;
import grafioschtrader.reportviews.DateTransactionCurrencypairMap;
import grafioschtrader.reportviews.securityaccount.SecurityPositionDynamicGrandSummary;
import grafioschtrader.reportviews.securityaccount.SecurityPositionDynamicGroupSummary;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.types.AssetclassType;

/**
 * Generic security position report generator that enables dynamic grouping by any single field within the Security
 * entity hierarchy. Provides flexible portfolio analysis by allowing users to organize position data according to
 * various classification criteria such as asset class, investment instrument type, or custom security attributes.
 *
 * <p>
 * This class extends the base security position reporting functionality with sophisticated reflection-based field
 * access, enabling runtime specification of grouping criteria without requiring compile-time knowledge of the specific
 * field structure. It supports nested property access using Apache Commons BeanUtils for maximum flexibility.
 * </p>
 *
 * <h3>Common Grouping Scenarios:</h3>
 * <p>
 * The class provides predefined field constants for frequently used grouping criteria:
 * </p>
 * <ul>
 * <li><strong>Asset Class Category:</strong> Groups by broad investment categories (stocks, bonds, etc.)</li>
 * <li><strong>Investment Instrument:</strong> Groups by specific instrument types within asset classes</li>
 * <li><strong>Asset Class ID:</strong> Groups by unique asset class identifiers for detailed analysis</li>
 * </ul>
 *
 * @param <T> the type of the grouping field value, enabling type-safe group key management and ensuring consistent
 *            typing across the grouping hierarchy
 */
public class SecurityGroupByBaseReport<T> extends SecurityPositionSummaryReport {
  public String fieldName;
  public String value;
  public static String ASSETCLASS_CATEGORY_FIELD_NAME = "assetClass.categoryType";
  public static String ASSETCLASS_SPEC_INVEST_INST_FIELD_NAME = "assetClass.specialInvestmentInstrument";
  public static String ASSETCLASS_ID_ASSETCLASS_FIELD_NAME = "assetClass.idAssetClass";

  public SecurityGroupByBaseReport(String fieldName) {
    super();
    this.fieldName = fieldName;
  }

  @Override
  protected SecurityPositionDynamicGrandSummary<SecurityPositionDynamicGroupSummary<T>> createGroupsAndCalcGrandTotal(
      final Tenant tenant, List<SecurityPositionSummary> securityPositionSummaryList,
      DateTransactionCurrencypairMap dateCurrencyMap) throws Exception {
    Map<T, SecurityPositionDynamicGroupSummary<T>> groupMap = new HashMap<>();
    var positions = securityPositionSummaryList.stream()
        .filter(p -> includeEmptyCashAccounts() || p.getSecurity().getIdSecuritycurrency() >= 0 || p.valueSecurity != 0)
        .toList();

    ReportHelper.loadUntilDateHistoryquotes(tenant.getIdTenant(), historyquoteJpaRepository, dateCurrencyMap);
    Map<String, Double> exchangeRates = reportExchangeRates(positions, dateCurrencyMap);

    for (final SecurityPositionSummary securityPositionSummary : positions) {
      Security security = securityPositionSummary.getSecurity();

      Double rate = exchangeRates.get(security.getCurrency());
      if (rate == null) {
        securityPositionSummary.priceMissing = true;
      }
      T groupValue = getGroupValue(security);
      SecurityPositionDynamicGroupSummary<T> securityPositionDynamicGroupSummary = groupMap.computeIfAbsent(groupValue,
          gv -> new SecurityPositionDynamicGroupSummary<>(gv));
      securityPositionSummary.calcMainCurrency(rate == null ? 0 : rate);
      securityPositionDynamicGroupSummary.addToGroupSummaryAndCalcGroupTotals(securityPositionSummary);
    }
    var summary = createAndCalcGrandTotal(groupMap, dateCurrencyMap);
    summary.exchangeRates = Map.copyOf(exchangeRates);
    return summary;
  }

  /** Most groupings omit empty cash; statements also list zero-balance accounts. */
  protected boolean includeEmptyCashAccounts() {
    return false;
  }

  /** Each grouping can define its reporting-date rate policy while retaining the rates used in the summary. */
  protected Map<String, Double> reportExchangeRates(List<SecurityPositionSummary> positions,
      DateTransactionCurrencypairMap currencyMap) {
    Map<String, Double> rates = new HashMap<>();
    for (String currency : positions.stream().map(p -> p.getSecurity().getCurrency()).distinct().toList()) {
      rates.put(currency, ReportHelper.getReportExchangeRate(currency, currencyMap, tradingDaysPlusJpaRepository));
    }
    return rates;
  }

  /**
   * Exchange rates of a report that must value a position the same way whatever else it shows. A historical valuation
   * takes the last close of each pair up to the cutoff, also on a non-trading day; a current one the last price. Rates
   * that are missing, non-finite or not positive are left out, so the position is marked as missing a price instead of
   * failing the report.
   *
   * @param positions   positions of the report, whose currencies need a rate
   * @param currencyMap main currency, valuation date and the currency pairs of the tenant
   * @return rate to the main currency by currency, the main currency itself with 1
   */
  protected Map<String, Double> cutoffExchangeRates(List<SecurityPositionSummary> positions,
      DateTransactionCurrencypairMap currencyMap) {
    Map<String, Double> rates = new HashMap<>();
    rates.put(currencyMap.getMainCurrency(), 1.0);
    var currencies = positions.stream().map(p -> p.getSecurity().getCurrency()).distinct().toList();
    var pairs = currencyMap.getCurrencypairFromToCurrencyMap().values().stream()
        .filter(
            p -> p.getToCurrency().equals(currencyMap.getMainCurrency()) && currencies.contains(p.getFromCurrency()))
        .toList();
    if (!currencyMap.isUntilDateEqualNowOrAfter()) {
      if (!pairs.isEmpty()) {
        var quotes = historyquoteJpaRepository.getIdDateCloseByIdsAndDate(
            pairs.stream().map(p -> p.getIdSecuritycurrency()).toList(), currencyMap.getUntilDate());
        quotes.forEach(q -> pairs.stream().filter(p -> p.getIdSecuritycurrency().equals(q.getIdSecuritycurrency()))
            .findFirst().ifPresent(p -> rates.put(p.getFromCurrency(), q.getClose())));
      }
    } else {
      pairs.stream().filter(p -> p.getSLast() != null).forEach(p -> rates.put(p.getFromCurrency(), p.getSLast()));
    }
    rates.entrySet().removeIf(e -> e.getValue() == null || !Double.isFinite(e.getValue()) || e.getValue() <= 0);
    return rates;
  }

  /**
   * Creates the final grand summary by aggregating all group summaries and calculating comprehensive totals across the
   * entire portfolio. This method produces the top-level summary structure that provides both detailed group-by-group
   * analysis and overall portfolio totals for complete investment analysis.
   *
   * <p>
   * The groups are added in the natural order of their group value, an enum such as the asset class in its declaration
   * order, a text alphabetically, a group without value last. The group map is a hash map, and an enum key has the
   * identity hash code of its constant, which changes with every start of the JVM; iterating the map directly would
   * show the groups in an order that differs from one server start to the next.
   * </p>
   *
   * @param groupMap        the map of grouped position summaries organized by field value
   * @param dateCurrencyMap currency context for precision settings and final calculations
   * @return comprehensive grand summary with grouped positions and portfolio-wide totals
   */
  @SuppressWarnings("unchecked")
  protected SecurityPositionDynamicGrandSummary<SecurityPositionDynamicGroupSummary<T>> createAndCalcGrandTotal(
      Map<T, SecurityPositionDynamicGroupSummary<T>> groupMap, DateTransactionCurrencypairMap dateCurrencyMap) {
    final SecurityPositionDynamicGrandSummary<SecurityPositionDynamicGroupSummary<T>> securityPositionGrandSummary = new SecurityPositionDynamicGrandSummary<>(
        dateCurrencyMap.getMainCurrency(),
        globalparametersService.getPrecisionForCurrency(dateCurrencyMap.getMainCurrency()));
    Comparator<Object> byGroupValue = Comparator.nullsLast((a, b) -> ((Comparable<Object>) a).compareTo(b));
    groupMap.entrySet().stream().sorted(Map.Entry.comparingByKey(byGroupValue))
        .forEach(ospcs -> securityPositionGrandSummary.calcGrandTotal(
            (SecurityPositionDynamicGroupSummary<SecurityPositionDynamicGroupSummary<T>>) ospcs.getValue()));
    securityPositionGrandSummary.roundGrandTotals();
    securityPositionGrandSummary.calcShareOfTotalPercentages();
    return securityPositionGrandSummary;
  }

  /**
   * Transforms cash accounts into pseudo-security representations for inclusion in asset class-based portfolio
   * analysis. This sophisticated process creates Security-like objects for each cash account, enabling unified
   * treatment of both invested assets and liquid cash within the portfolio reporting framework.
   *
   * <p>
   * The transformation process implements several critical features:
   * </p>
   *
   * <h4>Asset Class Assignment Strategy:</h4>
   * <ul>
   * <li><strong>Main Currency Cash:</strong> Assigned to CURRENCY_CASH asset class for domestic currency liquidity
   * tracking</li>
   * <li><strong>Foreign Currency Cash:</strong> Assigned to CURRENCY_FOREIGN asset class for international exposure and
   * currency risk assessment</li>
   * </ul>
   *
   * <h4>Pseudo-Security Creation:</h4>
   * <p>
   * Each cash account is transformed into a Security object with:
   * </p>
   * <ul>
   * <li><strong>Negative ID Convention:</strong> Uses negative cash account ID to distinguish from real securities and
   * prevent ID conflicts</li>
   * <li><strong>Descriptive Naming:</strong> Preserves cash account name for clear identification in reports and
   * drill-down analysis</li>
   * </ul>
   *
   * <h4>Balance Calculation:</h4>
   * <p>
   * Implements accurate balance determination using transaction-based calculation rather than cached balances, ensuring
   * temporal consistency with the report's date parameters. The calculation includes all transactions up to and
   * including the report date, providing accurate point-in-time cash position representation.
   * </p>
   *
   * <h4>Integration with Portfolio Structure:</h4>
   * <p>
   * Processes all portfolios within the tenant's structure, ensuring comprehensive coverage of cash positions across
   * different investment accounts and strategies. Each cash account is processed individually to maintain granular
   * visibility while enabling aggregation at the asset class level.
   * </p>
   *
   * <p>
   * The resulting pseudo-securities integrate seamlessly with the base reporting infrastructure, participating in
   * currency normalization, precision handling, and hierarchical aggregation alongside traditional securities.
   * </p>
   *
   * @param tenant                      the tenant whose portfolios contain cash accounts to be processed
   * @param securityPositionSummaryList the list to be augmented with cash position summaries
   * @param dateCurrencyMap             currency context and date parameters for balance calculation
   */
  protected void addCashaccountAsASecurity(final Tenant tenant,
      List<SecurityPositionSummary> securityPositionSummaryList, DateTransactionCurrencypairMap dateCurrencyMap) {
    addCashaccountAsASecurity(tenant, securityPositionSummaryList, dateCurrencyMap, null);
  }

  /** Adds each cash account of the requested scope once, including cash-only portfolios. */
  protected void addCashaccountAsASecurity(Tenant tenant, List<SecurityPositionSummary> securityPositionSummaryList,
      DateTransactionCurrencypairMap dateCurrencyMap, Integer idPortfolio) {
    Assetclass assetclassMainCurrency = new Assetclass();
    assetclassMainCurrency.setCategoryType(AssetclassType.CURRENCY_CASH);
    Assetclass assetclassForeignCurrency = new Assetclass();
    assetclassForeignCurrency.setCategoryType(AssetclassType.CURRENCY_FOREIGN);
    LocalDate untilDatePlus = dateCurrencyMap.getUntilDate().plusDays(1);

    tenant.getPortfolioList().stream().filter(p -> idPortfolio == null || idPortfolio.equals(p.getIdPortfolio()))
        .forEach(portfolio -> {
          portfolio.getCashaccountList().forEach(cashaccount -> {
            Security security = new Security();
            security.setIdSecuritycurrency(cashaccount.getId() * -1);
            security.setName(cashaccount.getName());
            security.setCurrency(cashaccount.getCurrency());
            SecurityPositionSummary securityPositionSummary = new SecurityPositionSummary(
                dateCurrencyMap.getMainCurrency(), security, globalparametersService.getCurrencyPrecision());
            securityPositionSummaryList.add(securityPositionSummary);

            securityPositionSummary.valueSecurity = cashaccount
                .calculateBalanceOnTransactions(untilDatePlus.atStartOfDay());
            // securityPositionSummary.valueSecurity = cashaccount.getBalance();
            if (cashaccount.getCurrency().equals(dateCurrencyMap.getMainCurrency())) {
              security.setAssetClass(assetclassMainCurrency);
            } else {
              security.setAssetClass(assetclassForeignCurrency);
            }
          });
        });
  }

  @SuppressWarnings("unchecked")
  protected T getGroupValue(Security security)
      throws IllegalAccessException, InvocationTargetException, NoSuchMethodException {
    return (T) PropertyUtils.getNestedProperty(security, fieldName);
  }

}
