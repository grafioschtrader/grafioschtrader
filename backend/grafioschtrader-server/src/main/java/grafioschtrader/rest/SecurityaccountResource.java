package grafioschtrader.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.context.MessageSource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import grafiosch.common.ClientClock;
import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.entities.User;
import grafiosch.rest.UpdateCreateDeleteWithTenantJpaRepository;
import grafiosch.rest.UpdateCreateDeleteWithTenantResource;
import grafioschtrader.algo.RebalancingPlan;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.dto.FeeModelComparisonResponse;
import grafioschtrader.dto.FxMarkupPreviewRequest;
import grafioschtrader.dto.FxObservationReport;
import grafioschtrader.dto.FxQuote;
import grafioschtrader.dto.TradingPeriodTransactionSummary;
import grafioschtrader.dto.TransactionCostEstimateRequest;
import grafioschtrader.dto.TransactionCostEstimateResult;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.reports.LookThroughReport;
import grafioschtrader.reports.SectorAllocationReport;
import grafioschtrader.reports.SecurityGroupByAlgoBucketRebalancingReport;
import grafioschtrader.reports.SecurityGroupByAssetclassSubCategoryReport;
import grafioschtrader.reports.SecurityGroupByAssetclassWithCashReport;
import grafioschtrader.reports.SecurityGroupByBaseReport;
import grafioschtrader.reports.SecurityGroupBySectorReport;
import grafioschtrader.reports.SecurityPositionByCurrencyGrandSummaryReport;
import grafioschtrader.reportviews.securityaccount.BondStructureDto;
import grafioschtrader.reportviews.securityaccount.CommodityStructureDto;
import grafioschtrader.reportviews.securityaccount.CountryAllocationDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto;
import grafioschtrader.reportviews.securityaccount.LookThroughOverlapDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto;
import grafioschtrader.reportviews.securityaccount.SecurityPositionGrandSummary;
import grafioschtrader.repository.HoldDailyTotalJpaRepository;
import grafioschtrader.repository.SecurityaccountJpaRepository;
import grafioschtrader.service.AlgoAccountPriorityService;
import grafioschtrader.service.AlgoRebalancingService;
import grafioschtrader.service.FeeModelResolver;
import grafioschtrader.service.FxMarkupPreviewService;
import grafioschtrader.service.FxObservationService;
import grafioschtrader.service.TransactionCostEvalExEstimator;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping(RequestGTMappings.SECURITYACCOUNT_MAP)
@Tag(name = Securityaccount.TABNAME, description = "Controller for security account")
public class SecurityaccountResource extends UpdateCreateDeleteWithTenantResource<Securityaccount> {

  @Autowired
  private FxObservationService fxObservationService;

  @Operation(summary = "Observe recorded account FX rates against exact-date EOD closes, with optional tariff comparison")
  @GetMapping(value = "/{id}/fxobservations", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<FxObservationReport> fxObservations(@PathVariable Integer id,
      @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return ResponseEntity.ok(fxObservationService.account(id, user.getIdTenant(), from, to));
  }

  @Autowired
  private FxMarkupPreviewService fxMarkupPreviewService;

  @Operation(summary = "Preview an account's FX markup using its unsaved override and inherited plan tariff")
  @PostMapping(value = "/estimatefxmarkupyaml", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<FxQuote> estimateFxMarkup(@RequestBody FxMarkupPreviewRequest request) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return ResponseEntity.ok(fxMarkupPreviewService.account(request, user.getIdTenant()));
  }

  @Autowired
  private SecurityaccountJpaRepository securityaccountJpaRepository;

  @Autowired
  private HoldDailyTotalJpaRepository holdDailyTotalJpaRepository;

  @Autowired
  private SecurityPositionByCurrencyGrandSummaryReport securityPositionGrandSummaryReport;

  @Autowired
  private SecurityGroupByAssetclassWithCashReport securityGroupByAssetclassWithCashReport;

  @Autowired
  private SectorAllocationReport sectorAllocationReport;

  @Autowired
  private LookThroughReport lookThroughReport;

  @Autowired
  private FeatureConfig featureConfig;

  @Autowired
  private TransactionCostEvalExEstimator transactionCostEvalExEstimator;

  @Autowired
  private AutowireCapableBeanFactory beanFactory;

  @Autowired
  private AlgoRebalancingService algoRebalancingService;

  @Autowired
  private MessageSource messageSource;

  @Autowired
  private AlgoAccountPriorityService algoAccountPriorityService;

  public SecurityaccountResource() {
    super(Securityaccount.class);
  }

  /*
   * private final Logger log = LoggerFactory.getLogger(this.getClass());
   *
   *
   * @DeleteMapping(value = "/{idSecuritycashaccount}", produces = APPLICATION_JSON_VALUE) public ResponseEntity<Void>
   * deleteSecurityaccount(@PathVariable final Integer idSecuritycashaccount) {
   * log.debug("Delete by id Securityaccount : {}", idSecuritycashaccount); final User user = (User)
   * SecurityContextHolder.getContext().getAuthentication().getDetails();
   * securityaccountJpaRepository.deleteSecurityaccount(idSecuritycashaccount, user.getIdTenant());
   *
   * return ResponseEntity.ok().build(); }
   */
  @Override
  protected UpdateCreateDeleteWithTenantJpaRepository<Securityaccount> getUpdateCreateJpaRepository() {
    return securityaccountJpaRepository;
  }

  @Operation(summary = "Get transaction summaries grouped by instrument type for a security account", description = """
      Returns the count and latest transaction date for each (specialInvestmentInstrument, categoryType)
      combination within the specified security account. Used by the frontend to prevent deletion or
      shortening of trading periods that still cover existing transactions.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idSecurityaccount}/transactionsummaries", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<TradingPeriodTransactionSummary>> getTransactionSummaries(
      @PathVariable Integer idSecurityaccount) {
    return new ResponseEntity<>(securityaccountJpaRepository.getTransactionSummaries(idSecurityaccount), HttpStatus.OK);
  }

  @Operation(summary = "Compare actual transaction costs with EvalEx fee model estimates", description = """
      Loads BUY/SELL transactions for the specified security account, evaluates the YAML fee model
      configured on its TradingPlatformPlan, and returns a comparison of actual vs estimated costs
      with summary statistics.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idSecurityaccount}/feemodelcomparison", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<FeeModelComparisonResponse> getFeeModelComparison(@PathVariable Integer idSecurityaccount,
      @RequestParam(defaultValue = "true") boolean excludeZeroCost) {
    return new ResponseEntity<>(securityaccountJpaRepository.getFeeModelComparison(idSecurityaccount, excludeZeroCost),
        HttpStatus.OK);
  }

  @Operation(summary = "Security accounts that may be named as trading priority of an algo node", description = """
      Returns the tenant's security accounts whose trading periods allow the instrument type, labelled
      'portfolio / account'. The type is taken from the instrument when idSecuritycurrency is given, else from the
      asset class when idAssetClass is given; with neither, as for a custom category, every account is returned.
      Period dates are not considered, because a simulation replays past years.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/algoaccountoptions", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<ValueKeyHtmlSelectOptions>> getAlgoAccountOptions(
      @RequestParam(required = false) Integer idSecuritycurrency,
      @RequestParam(required = false) Integer idAssetClass) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(
        algoAccountPriorityService.getOptions(user.getIdTenant(), idSecuritycurrency, idAssetClass), HttpStatus.OK);
  }

  @Operation(summary = "Estimate transaction cost from inline YAML fee model", description = """
      Resolves the unsaved document for a securities account owned by the active tenant. An empty or FX-only
      account document inherits the plan's commissions. This preview does not save the document. A portfolioTotal or
      tenantTotal left empty is taken from the daily total value of the last day before the transaction date, for the
      portfolio of the account and for the tenant.""", tags = { Securityaccount.TABNAME })
  @PostMapping(value = "/estimatecostyaml", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<TransactionCostEstimateResult> estimateCostFromYaml(
      @RequestBody TransactionCostEstimateRequest request) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    try {
      var account = fxMarkupPreviewService.ownedAccount(request.getIdSecurityaccount(), user.getIdTenant());
      fillTotals(request, account);
      var model = FeeModelResolver.resolve(account, request.getYaml());
      return ResponseEntity
          .ok(model.commissionYaml() == null ? TransactionCostEstimateResult.error("No commission model configured")
              : transactionCostEvalExEstimator.evaluateYaml(model.commissionYaml(), request));
    } catch (IllegalArgumentException e) {
      return ResponseEntity.ok(TransactionCostEstimateResult.error(e.getMessage()));
    }
  }

  /**
   * Completes the fee model variables portfolioTotal and tenantTotal the user left empty with the daily total value of
   * the last day before the transaction date. A value that has not been computed stays empty, so that a rule using it
   * reports an error instead of grading the fee against 0.
   */
  private void fillTotals(TransactionCostEstimateRequest request, Securityaccount account) {
    LocalDate date = request.getTransactionDate() == null || request.getTransactionDate().isBlank()
        ? ClientClock.today()
        : LocalDate.parse(request.getTransactionDate());
    if (request.getPortfolioTotal() == null && account.getPortfolio() != null) {
      request.setPortfolioTotal(holdDailyTotalJpaRepository
          .getLastOnOrBefore(account.getIdTenant(), account.getPortfolio().getIdPortfolio(), date.minusDays(1))
          .totalBalanceMC());
    }
    if (request.getTenantTotal() == null) {
      request.setTenantTotal(holdDailyTotalJpaRepository
          .getLastOnOrBefore(account.getIdTenant(), null, date.minusDays(1)).totalBalanceMC());
    }
  }

  // ============================================================================
  // TENANT LEVEL REPORTS
  // ============================================================================
  @Operation(summary = "Get tenant security positions grouped by asset class including cash holdings", description = """
      Generates a comprehensive portfolio report that groups security positions by asset class type and includes cash
      account holdings as pseudo-securities. Cash holdings are classified as CURRENCY_CASH (main currency) or
      CURRENCY_FOREIGN (foreign currencies). Provides complete portfolio allocation analysis with multi-currency
      support and normalization to tenant's main currency.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/tenantsecurityaccountsummary/assetclasstypewithcash", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityGroupByAssetclassWithCashReportByTenant(
      @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(securityGroupByAssetclassWithCashReport
        .getSecurityPositionGrandSummaryIdTenant(includeClosedPosition, untilDate), HttpStatus.OK);
  }

  @Operation(summary = "Get the tenant portfolio compared against the allocation of one strategy", description = """
      Returns the same positions and cash accounts as the asset class report, grouped by the buckets of the selected
      AlgoTop, and adds target share, actual share, deviation and the recommended action to every row, group and to
      the report as a whole. Two groups carry no target: the cash accounts, and the holdings the hierarchy does not
      mention. Recommendations are proposals; nothing is booked. The comparison is calculated against a completed
      closing day, which is reported back as valuationDate.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/tenantsecurityaccountsummary/rebalancing/{idAlgoTop}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getRebalancingReportByTenant(
      @PathVariable final Integer idAlgoTop, @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    // The hierarchy always belongs to the main tenant, even when a simulation environment is active, while the
    // positions being compared belong to the tenant the user is currently working in.
    LocalDate today = ClientClock.today();
    LocalDate valuationDate = untilDate == null || !untilDate.isBefore(today) ? today.minusDays(1) : untilDate;
    Locale locale = user.createAndGetJavaLocale();
    RebalancingPlan plan = algoRebalancingService.planById(user.getIdTenant(), user.getActualIdTenant(), idAlgoTop,
        valuationDate, locale);
    var report = new SecurityGroupByAlgoBucketRebalancingReport(plan,
        messageSource.getMessage("REBALANCING_GROUP_CASH", null, locale),
        messageSource.getMessage("REBALANCING_GROUP_UNALLOCATED", null, locale));
    beanFactory.autowireBean(report);
    return new ResponseEntity<>(report.getSecurityPositionGrandSummaryIdTenant(includeClosedPosition, valuationDate),
        HttpStatus.OK);
  }

  @Operation(summary = "Get tenant security positions grouped by trading currency", description = """
      Creates position summaries for all tenant portfolios grouped by their trading currency. Provides currency
      exposure analysis and facilitates foreign exchange risk assessment. Each currency group shows total holdings,
      current values, and performance metrics in that specific currency.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/tenantsecurityaccountsummary/currency", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryTenant(
      @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(
        securityPositionGrandSummaryReport.getSecurityPositionGrandSummaryIdTenant(includeClosedPosition, untilDate),
        HttpStatus.OK);
  }

  @Operation(summary = "Get tenant security positions grouped by asset class type", description = """
      Groups tenant security positions by broad investment categories such as EQUITIES, FIXED_INCOME, MONEY_MARKET,
      COMMODITIES, REAL_ESTATE, MULTI_ASSET, CONVERTIBLE_BOND, CREDIT_DERIVATIVE, and CURRENCY_PAIR. Excludes cash
      positions for focus on invested assets only.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/tenantsecurityaccountsummary/assetclasstype", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryByAssetclassTypeAndTenant(
      @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(
        getDynamicGroupReport(AssetclassType.class, SecurityGroupByBaseReport.ASSETCLASS_CATEGORY_FIELD_NAME)
            .getSecurityPositionGrandSummaryIdTenant(includeClosedPosition, untilDate),
        HttpStatus.OK);
  }

  @Operation(summary = "Get tenant security positions grouped by special investment instrument", description = """
      Groups positions by specific investment vehicle types such as DIRECT_INVESTMENT, ETF, MUTUAL_FUND,
      PENSION_FUNDS, CFD, FOREX, ISSUER_RISK_PRODUCT, and NON_INVESTABLE_INDICES. Enables analysis of how
      investments are structured across different instrument types within asset classes.""", tags = {
      Securityaccount.TABNAME })
  @GetMapping(value = "tenantsecurityaccountsummary/specialinvestmentinstrument", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryBySpecInvestInstAndTenant(
      @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(getDynamicGroupReport(SpecialInvestmentInstruments.class,
        SecurityGroupByBaseReport.ASSETCLASS_SPEC_INVEST_INST_FIELD_NAME)
            .getSecurityPositionGrandSummaryIdTenant(includeClosedPosition, untilDate),
        HttpStatus.OK);
  }

  @Operation(summary = "Get tenant security positions grouped by asset class subcategory with localization", description = """
      Groups positions by detailed asset class subcategories that provide more granular classification than main
      asset classes. Subcategories are displayed in the user's preferred language for enhanced accessibility and
      regional compliance requirements. Examples include 'emerging markets' or 'developed countries' within
      EQUITIES.""", tags = {
      Securityaccount.TABNAME })
  @GetMapping(value = "/tenantsecurityaccountsummary/subcategorynls", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryBySubCategoryNLSAndTenant(
      @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(
        getAssetclassSubCategoryReport().getSecurityPositionGrandSummaryIdTenant(includeClosedPosition, untilDate),
        HttpStatus.OK);
  }

  @Operation(summary = "Group tenant positions by dominant sector", description = """
      Groups every security position of the tenant under the sector that holds at least the configured dominant share
      of its published distribution. A fund without such a sector is DIVERSIFIED, a position without a profile
      UNCLASSIFIED. The answer carries the as-of range and the warnings of the classification at the top level.
      Answers 404 while the sector feature is switched off.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/tenantsecurityaccountsummary/sector", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryBySectorAndTenant(
      @RequestParam() boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity
        .ok(getSectorReport().getSecurityPositionGrandSummaryIdTenant(includeClosedPosition, untilDate));
  }

  @Operation(summary = "Split tenant positions across economic sectors", description = """
      Attributes the account value of every security position of the tenant to the sectors of its published
      distribution, multiplied by the leverage factor; a leverage offset, margin instruments and optionally the cash
      accounts close the rows on the denominator. Each row lists its contributions for the drill-down. Answers 404
      while the sector feature is switched off.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/tenantsectorallocation", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorAllocationDto> getSectorAllocationByTenant(
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate,
      @RequestParam(defaultValue = "false") boolean includeCash,
      @RequestParam(defaultValue = "false") boolean macroGroups) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(sectorAllocationReport.getAllocation(null, untilDate, includeCash, macroGroups));
  }

  @Operation(summary = "Look through the tenant's positions to the companies they hold", description = """
      Exposure of all portfolios of the tenant to equity issues, held directly or through the published composition
      of a fund, grouped by company key where one is set. Fund remainders, non-equity parts, leverage offsets, margin
      instruments and, by default, the cash accounts close the rows on the denominator. The latest composition serves
      every valuation date. Answers 404 while the sector feature is switched off.""", tags = {
      Securityaccount.TABNAME })
  @GetMapping(value = "/tenantlookthrough", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<LookThroughDto> getLookThroughByTenant(
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate,
      @RequestParam(defaultValue = "true") boolean includeCash) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(lookThroughReport.getLookThrough(null, untilDate, includeCash));
  }

  @Operation(summary = "Countries of the tenant's positions", description = """
      Exposure of the tenant to the countries of equity issues and bond issuers by asset class. Funds contribute
      the countries of their holdings and any remainder to the unknown country of the held class. Leverage offsets,
      excluded instruments and optional cash reconcile the totals. Returns 404 when disabled.""", tags = {
      Securityaccount.TABNAME })
  @GetMapping(value = "/tenantcountries", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<CountryAllocationDto> getCountriesByTenant(
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate,
      @RequestParam(defaultValue = "true") boolean includeCash) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(lookThroughReport.getCountries(null, untilDate, includeCash));
  }

  @Operation(summary = "Debt structure of the tenant's bond positions", description = """
      Groups the fixed-income and convertible-bond classes of the tenant's look-through by bond issuer type and market
      class of the issuer's country. Closing rows reconcile each bond class with the look-through total. Returns 404
      when disabled.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/tenantbondstructure", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<BondStructureDto> getBondStructureByTenant(
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(lookThroughReport.getBondStructure(null, untilDate));
  }

  @Operation(summary = "Commodity structure of the tenant's commodity positions", description = """
      Two-level breakdown of open COMMODITIES positions by commodity group and, unless groupOnly is true, individual
      commodity type, including gross coverage figures and closing rows. Returns 404 when disabled.""", tags = {
      Securityaccount.TABNAME })
  @GetMapping(value = "/tenantcommoditystructure", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<CommodityStructureDto> getCommodityStructureByTenant(
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate,
      @RequestParam(defaultValue = "false") boolean groupOnly) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(lookThroughReport.getCommodityStructure(null, untilDate, groupOnly));
  }

  @Operation(summary = "Overlap of the funds held by the tenant", description = """
      Pairwise overlap at company and issue level of the held funds with a published composition, measured on the
      compositions before the leverage of the held product. Returns 404 when disabled.""", tags = {
      Securityaccount.TABNAME })
  @GetMapping(value = "/tenantlookthroughoverlap", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<LookThroughOverlapDto> getLookThroughOverlapByTenant(
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(lookThroughReport.getOverlap(null, untilDate));
  }

  @Operation(summary = "Get tenant security positions grouped by unique asset class identifier", description = """
      Groups positions by unique asset class ID for detailed analysis and cross-referencing with asset class master
      data. Useful for technical integrations and detailed portfolio analytics where specific asset class
      identification is required.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "tenantsecurityaccountsummary/idassetclass", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryByAssetclassAndTenant(
      @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(
        getDynamicGroupReport(Integer.class, SecurityGroupByBaseReport.ASSETCLASS_ID_ASSETCLASS_FIELD_NAME)
            .getSecurityPositionGrandSummaryIdTenant(includeClosedPosition, untilDate),
        HttpStatus.OK);
  }

  // ============================================================================
  // PORTFOLIO LEVEL REPORTS
  // ============================================================================
  @Operation(summary = "Get portfolio security positions grouped by asset class including cash holdings", description = """
      The asset class report with cash for a single portfolio: its security positions grouped by asset class type and
      its cash accounts as pseudo-securities, valued in the currency of the portfolio. Cash in that currency is
      CURRENCY_CASH, cash in any other currency CURRENCY_FOREIGN. Also returns the holdings treemap. Validates user
      access to the requested portfolio.""", tags = {
      Securityaccount.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliosecurityaccountsummary/assetclasstypewithcash", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityGroupByAssetclassWithCashReportByPortfolio(
      @PathVariable final Integer idPortfolio, @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(securityGroupByAssetclassWithCashReport
        .getSecurityPositionGrandSummaryIdPortfolio(idPortfolio, includeClosedPosition, untilDate), HttpStatus.OK);
  }

  @Operation(summary = "Get portfolio security positions grouped by trading currency", description = """
      Creates position summaries for a specific portfolio grouped by trading currency. Provides portfolio-level
      currency exposure analysis and enables assessment of foreign exchange risk within the selected portfolio.
      Validates user access to the requested portfolio.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliosecurityaccountsummary/currency", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryPortfolio(
      @PathVariable final Integer idPortfolio, @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(securityPositionGrandSummaryReport
        .getSecurityPositionGrandSummaryIdPortfolio(idPortfolio, includeClosedPosition, untilDate), HttpStatus.OK);
  }

  @Operation(summary = "Get portfolio security positions grouped by asset class type", description = """
      Groups security positions within a specific portfolio by broad investment categories. Provides portfolio-level
      asset allocation analysis showing distribution across EQUITIES, FIXED_INCOME, COMMODITIES, and other major
      asset classes. Excludes cash positions.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliosecurityaccountsummary/assetclasstype", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryByAssetclassTypeAndPortfolio(
      @PathVariable final Integer idPortfolio, @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(
        getDynamicGroupReport(AssetclassType.class, SecurityGroupByBaseReport.ASSETCLASS_CATEGORY_FIELD_NAME)
            .getSecurityPositionGrandSummaryIdPortfolio(idPortfolio, includeClosedPosition, untilDate),
        HttpStatus.OK);
  }

  @Operation(summary = "Get portfolio security positions grouped by special investment instrument", description = """
      Groups positions within a specific portfolio by investment vehicle types such as ETFs, mutual funds, direct
      investments, CFDs, and other instruments. Enables analysis of investment structure and instrument
      diversification within the portfolio.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliosecurityaccountsummary/specialinvestmentinstrument", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryBySpecInvestInstAndPortfolio(
      @PathVariable final Integer idPortfolio, @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(
        getDynamicGroupReport(SpecialInvestmentInstruments.class,
            SecurityGroupByBaseReport.ASSETCLASS_SPEC_INVEST_INST_FIELD_NAME)
                .getSecurityPositionGrandSummaryIdPortfolio(idPortfolio, includeClosedPosition, untilDate),
        HttpStatus.OK);
  }

  @Operation(summary = "Get portfolio security positions grouped by asset class subcategory with localization", description = """
      Groups positions within a specific portfolio by detailed asset class subcategories displayed in the user's
      preferred language. Provides granular portfolio allocation analysis beyond main asset classes, such as
      geographical or sector-based subdivisions.""", tags = {
      Securityaccount.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliosecurityaccountsummary/subcategorynls", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryBySubCategoryNLSAndPortfolio(
      @PathVariable final Integer idPortfolio, @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(getAssetclassSubCategoryReport().getSecurityPositionGrandSummaryIdPortfolio(idPortfolio,
        includeClosedPosition, untilDate), HttpStatus.OK);
  }

  @Operation(summary = "Group portfolio positions by dominant sector", description = """
      The grouping by dominant sector limited to one portfolio of the tenant, valued in the currency of the
      portfolio. Answers 404 while the sector feature is switched off.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliosecurityaccountsummary/sector", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryBySectorAndPortfolio(
      @PathVariable Integer idPortfolio, @RequestParam() boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(
        getSectorReport().getSecurityPositionGrandSummaryIdPortfolio(idPortfolio, includeClosedPosition, untilDate));
  }

  @Operation(summary = "Split portfolio positions across economic sectors", description = """
      The sector allocation limited to one portfolio of the tenant, valued in the currency of the portfolio; a
      portfolio holding only cash is a valid scope. Answers 404 while the sector feature is switched
      off.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliosectorallocation", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorAllocationDto> getSectorAllocationByPortfolio(@PathVariable Integer idPortfolio,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate,
      @RequestParam(defaultValue = "false") boolean includeCash,
      @RequestParam(defaultValue = "false") boolean macroGroups) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(sectorAllocationReport.getAllocation(idPortfolio, untilDate, includeCash, macroGroups));
  }

  @Operation(summary = "Look through one portfolio's positions to the companies they hold", description = """
      The company look-through limited to one portfolio of the tenant, valued in the currency of the portfolio; a
      portfolio holding only cash is a valid scope. Answers 404 while the sector feature is switched off.""", tags = {
      Securityaccount.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliolookthrough", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<LookThroughDto> getLookThroughByPortfolio(@PathVariable Integer idPortfolio,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate,
      @RequestParam(defaultValue = "true") boolean includeCash) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(lookThroughReport.getLookThrough(idPortfolio, untilDate, includeCash));
  }

  @Operation(summary = "Countries of the positions of one portfolio", description = """
      Country allocation by asset class for a single portfolio, valued in its currency. Answers
      404 while the sector feature is switched off.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliocountries", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<CountryAllocationDto> getCountriesByPortfolio(@PathVariable Integer idPortfolio,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate,
      @RequestParam(defaultValue = "true") boolean includeCash) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(lookThroughReport.getCountries(idPortfolio, untilDate, includeCash));
  }

  @Operation(summary = "Debt structure of the bond positions of one portfolio", description = """
      Bond issuer type and market class breakdown for the fixed-income and convertible-bond classes of one portfolio,
      valued in its currency. Returns 404 while the sector feature is switched off.""", tags = {
      Securityaccount.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliobondstructure", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<BondStructureDto> getBondStructureByPortfolio(@PathVariable Integer idPortfolio,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(lookThroughReport.getBondStructure(idPortfolio, untilDate));
  }

  @Operation(summary = "Commodity structure of the commodity positions of one portfolio", description = """
      Two-level breakdown of open COMMODITIES positions of one portfolio by commodity group and, unless groupOnly is
      true, individual commodity type, valued in the portfolio currency. Returns 404 while disabled.""", tags = {
      Securityaccount.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliocommoditystructure", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<CommodityStructureDto> getCommodityStructureByPortfolio(@PathVariable Integer idPortfolio,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate,
      @RequestParam(defaultValue = "false") boolean groupOnly) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(lookThroughReport.getCommodityStructure(idPortfolio, untilDate, groupOnly));
  }

  @Operation(summary = "Overlap of the funds held in one portfolio", description = """
      The fund overlap limited to one portfolio of the tenant. Answers 404 while the sector feature is switched
      off.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliolookthroughoverlap", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<LookThroughOverlapDto> getLookThroughOverlapByPortfolio(@PathVariable Integer idPortfolio,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(lookThroughReport.getOverlap(idPortfolio, untilDate));
  }

  @Operation(summary = "Get portfolio security positions grouped by unique asset class identifier", description = """
      Groups positions within a specific portfolio by unique asset class ID for detailed technical analysis and
      cross-referencing. Useful for portfolio analytics requiring specific asset class identification and master
      data integration.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliosecurityaccountsummary/idassetclass", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryByAssetclassAndPortfolio(
      @PathVariable final Integer idPortfolio, @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(
        getDynamicGroupReport(Integer.class, SecurityGroupByBaseReport.ASSETCLASS_ID_ASSETCLASS_FIELD_NAME)
            .getSecurityPositionGrandSummaryIdPortfolio(idPortfolio, includeClosedPosition, untilDate),
        HttpStatus.OK);
  }

  // ============================================================================
  // SECURITY ACCOUNT LEVEL REPORTS
  // ============================================================================

  @Operation(summary = "Get security account positions grouped by trading currency", description = """
      Creates position summaries for a specific security account grouped by trading currency. Provides account-level
      granularity for detailed position analysis, including all transactions, adjustments, and valuations for
      securities held within the specified account.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idSecurityaccount}/securityaccountsummary/currency", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getPostionSummarySecurityaccount(
      @PathVariable final Integer idSecurityaccount, @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(securityPositionGrandSummaryReport.getSecurityPositionGrandSummaryIdSecurityaccount(
        idSecurityaccount, includeClosedPosition, untilDate), HttpStatus.OK);
  }

  @Operation(summary = "Get security account positions grouped by asset class type", description = """
      Groups positions within a specific security account by broad investment categories. Provides detailed
      account-level asset allocation analysis showing how the account's holdings are distributed across different
      asset classes.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idSecurityaccount}/securityaccountsummary/assetclasstype", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getPostionSummarySecurityaccountByAssetclassTypeAndSecurityaccount(
      @PathVariable final Integer idSecurityaccount, @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(
        getDynamicGroupReport(AssetclassType.class, SecurityGroupByBaseReport.ASSETCLASS_CATEGORY_FIELD_NAME)
            .getSecurityPositionGrandSummaryIdSecurityaccount(idSecurityaccount, includeClosedPosition, untilDate),
        HttpStatus.OK);
  }

  @Operation(summary = "Get security account positions grouped by special investment instrument", description = """
      Groups positions within a specific security account by investment vehicle types. Enables detailed analysis of
      how investments within the account are structured across different instrument types such as ETFs, mutual
      funds, direct holdings, and derivatives.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idSecurityaccount}/securityaccountsummary/specialinvestmentinstrument", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getPostionSummarySecurityaccountBySpecInvestInstAndSecurityaccount(
      @PathVariable final Integer idSecurityaccount, @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(
        getDynamicGroupReport(SpecialInvestmentInstruments.class,
            SecurityGroupByBaseReport.ASSETCLASS_SPEC_INVEST_INST_FIELD_NAME)
                .getSecurityPositionGrandSummaryIdSecurityaccount(idSecurityaccount, includeClosedPosition, untilDate),
        HttpStatus.OK);
  }

  @Operation(summary = "Get security account positions grouped by asset class subcategory with localization", description = """
      Groups positions within a specific security account by detailed asset class subcategories displayed in the
      user's preferred language. Provides the most granular level of account position analysis with enhanced
      accessibility through localized subcategory names.""", tags = {
      Securityaccount.TABNAME })
  @GetMapping(value = "/{idSecurityaccount}/securityaccountsummary/subcategorynls", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryBySubCategoryNLSAndSecurityaccount(
      @PathVariable final Integer idSecurityaccount, @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(getAssetclassSubCategoryReport().getSecurityPositionGrandSummaryIdSecurityaccount(
        idSecurityaccount, includeClosedPosition, untilDate), HttpStatus.OK);
  }

  @Operation(summary = "Group security account positions by dominant sector", description = """
      The grouping by dominant sector limited to one security account of the tenant. Answers 404 while the sector
      feature is switched off.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idSecurityaccount}/securityaccountsummary/sector", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryBySectorAndSecurityaccount(
      @PathVariable Integer idSecurityaccount, @RequestParam() boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) LocalDate untilDate) throws Exception {
    if (!featureConfig.isSector()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(getSectorReport().getSecurityPositionGrandSummaryIdSecurityaccount(idSecurityaccount,
        includeClosedPosition, untilDate));
  }

  @Operation(summary = "Get security account positions grouped by unique asset class identifier", description = """
      Groups positions within a specific security account by unique asset class ID for detailed technical analysis.
      Provides the most granular level of position analysis with specific asset class identification for detailed
      portfolio analytics and master data integration.""", tags = { Securityaccount.TABNAME })
  @GetMapping(value = "/{idSecurityaccount}/securityaccountsummary/idassetclass", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityPositionGrandSummary> getSecurityPositionSummaryByAssetclassAndSecurityaccount(
      @PathVariable final Integer idSecurityaccount, @RequestParam() final boolean includeClosedPosition,
      @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) throws Exception {
    return new ResponseEntity<>(
        getDynamicGroupReport(Integer.class, SecurityGroupByBaseReport.ASSETCLASS_ID_ASSETCLASS_FIELD_NAME)
            .getSecurityPositionGrandSummaryIdSecurityaccount(idSecurityaccount, includeClosedPosition, untilDate),
        HttpStatus.OK);
  }

  private <T> SecurityGroupByBaseReport<T> getDynamicGroupReport(T type, String fieldName) {
    SecurityGroupByBaseReport<T> securityGroupByBaseReport = new SecurityGroupByBaseReport<>(fieldName);
    beanFactory.autowireBean(securityGroupByBaseReport);
    return securityGroupByBaseReport;
  }

  private SecurityGroupBySectorReport getSectorReport() {
    var report = new SecurityGroupBySectorReport();
    beanFactory.autowireBean(report);
    return report;
  }

  private SecurityGroupByAssetclassSubCategoryReport getAssetclassSubCategoryReport() {
    SecurityGroupByAssetclassSubCategoryReport securityGroupByAssetclassSubCategoryReport = new SecurityGroupByAssetclassSubCategoryReport();
    beanFactory.autowireBean(securityGroupByAssetclassSubCategoryReport);
    return securityGroupByAssetclassSubCategoryReport;
  }

}
