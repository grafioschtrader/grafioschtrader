package grafioschtrader.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.time.LocalDate;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import grafiosch.entities.User;
import grafiosch.rest.UpdateCreateDeleteWithTenantJpaRepository;
import grafiosch.rest.UpdateCreateDeleteWithTenantResource;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.reports.AccountPositionGroupSummaryReport;
import grafioschtrader.reports.RealizedGainReport;
import grafioschtrader.reports.SecurityDividendsReport;
import grafioschtrader.reports.SecurityTransactionCostReport;
import grafioschtrader.reportviews.account.AccountPositionGrandSummary;
import grafioschtrader.reportviews.germantax.GermanTaxYearReport;
import grafioschtrader.reportviews.realizedgain.RealizedGainGrandTotal;
import grafioschtrader.reportviews.securitydividends.SecurityDividendsChart;
import grafioschtrader.reportviews.securitydividends.SecurityDividendsGrandTotal;
import grafioschtrader.reportviews.transactioncost.TransactionCostGrandSummary;
import grafioschtrader.repository.PortfolioJpaRepository;
import grafioschtrader.repository.helper.GroupCurrency;
import grafioschtrader.repository.helper.GroupPortfolio;
import grafioschtrader.tax.germany.GermanTaxReportService;
import grafioschtrader.types.CostBasisMethod;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping(RequestGTMappings.PORTFOLIO_MAP)
@Tag(name = Portfolio.TABNAME, description = "Controller for portfolio")
public class PortfolioResource extends UpdateCreateDeleteWithTenantResource<Portfolio> {

  @Autowired
  private PortfolioJpaRepository portfolioJpaRepository;

  @Autowired
  private SecurityDividendsReport securityDividendsReport;

  @Autowired
  private RealizedGainReport realizedGainReport;

  @Autowired
  private GermanTaxReportService germanTaxReportService;

  @Autowired
  private AccountPositionGroupSummaryReport accountPositionGroupSummaryReport;

  @Autowired
  private SecurityTransactionCostReport securityTransactionCostReport;

  public PortfolioResource() {
    super(Portfolio.class);
  }

  @Operation(summary = "Get a portfolio by its Id", description = "", tags = { Portfolio.TABNAME })
  @GetMapping(value = "/{idPortfolio}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Portfolio> getPortfolioByIdPortfolio(
      @Parameter(description = "Id of portfolio", required = true) @PathVariable final Integer idPortfolio) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(portfolioJpaRepository.findByIdTenantAndIdPortfolio(user.getIdTenant(), idPortfolio),
        HttpStatus.OK);
  }

  @Operation(summary = "Get the portfofolio which the cash or security account belongs", description = "", tags = {
      Portfolio.TABNAME })
  @GetMapping(value = "/account/{idSecuritycashaccount}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Portfolio> getPortfolioByIdSecuritycashaccount(
      @Parameter(description = "Id of cash or security account", required = true) @PathVariable final Integer idSecuritycashaccount) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(portfolioJpaRepository.findBySecuritycashaccountList_idSecuritycashAccountAndIdTenant(
        idSecuritycashaccount, user.getIdTenant()), HttpStatus.OK);
  }

  @Operation(summary = "Get all portfolios for tenant sorted by portfolio name", description = "", tags = {
      Portfolio.TABNAME })
  @GetMapping(value = "/tenant", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<Portfolio>> getPortfoliosForTenantOrderByName() {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(portfolioJpaRepository.setExistingTransactionOnSecurityaccount(user.getIdTenant()),
        HttpStatus.OK);
  }

  @Operation(summary = "Get a summary of all cash and security accounts grouped by portfolio", description = "Best was to see value of teants portfolios until certain date", tags = {
      Portfolio.TABNAME })
  @GetMapping(value = "/securitycashaccountsummary/portfolio", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<AccountPositionGrandSummary> getAccountPositionSummaryGroupPortfolioTenant(
      @Parameter(description = "Until which date are transactions included", required = true) @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(accountPositionGroupSummaryReport.getAccountGrandSummaryIdTenant(user.getIdTenant(),
        new GroupPortfolio(), untilDate), HttpStatus.OK);
  }

  @Operation(summary = "Get a summary of all cash and security accounts grouped by currency", description = "Best was to see value of teants portfolios until certain date", tags = {
      Portfolio.TABNAME })
  @GetMapping(value = "/securitycashaccountsummary/currency", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<AccountPositionGrandSummary> getAccountPositionSummaryGroupCurrencyTenant(
      @Parameter(description = "Until which date are transactions included", required = true) @RequestParam() @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(accountPositionGroupSummaryReport.getAccountGrandSummaryIdTenant(user.getIdTenant(),
        new GroupCurrency(), untilDate), HttpStatus.OK);
  }

  @Operation(summary = "Returns a summary of dividends and interest grouped by year", description = "As a detail it contains the dividends per year and instrument", tags = {
      Portfolio.TABNAME })
  @GetMapping(value = "/dividends", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityDividendsGrandTotal> getDividenInterestByTenant(
      @Parameter(description = "List of security accounts Ids", required = true) @RequestParam() final List<Integer> idsSecurityaccount,
      @Parameter(description = "List of cash accounts Ids", required = true) @RequestParam() final List<Integer> idsCashaccount) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(securityDividendsReport.getSecurityDividendsGrandTotalByTenant(user.getIdTenant(),
        idsSecurityaccount, idsCashaccount), HttpStatus.OK);
  }

  @Operation(summary = "Returns the income and costs of the dividends report aggregated for charts", description = """
      Dividends, bond interest, cash account interest, withholding tax, fees and finance costs per year, per month and
      per asset class and instrument in the main currency. Uses the same transactions and exchange rates as /dividends.""", tags = {
      Portfolio.TABNAME })
  @GetMapping(value = "/dividendschart", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityDividendsChart> getDividendsChartByTenant(
      @Parameter(description = "List of security accounts Ids", required = true) @RequestParam() final List<Integer> idsSecurityaccount,
      @Parameter(description = "List of cash accounts Ids", required = true) @RequestParam() final List<Integer> idsCashaccount) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(securityDividendsReport.getSecurityDividendsChartByTenant(user.getIdTenant(),
        idsSecurityaccount, idsCashaccount), HttpStatus.OK);
  }

  @Operation(summary = "Returns the capital gains realized by sales, grouped by year", description = """
      A neutral report without any tax calculation. The cost basis method is average cost, FIFO or LIFO. Without a
      method, each security account calculates as tenant and portfolio have set it. The security account filter only
      selects the sales that are listed, it does not change the gain of a sale.""", tags = { Portfolio.TABNAME })
  @GetMapping(value = "/realizedgains", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<RealizedGainGrandTotal> getRealizedGainsByTenant(
      @Parameter(description = "List of security accounts Ids, -1 for all", required = true) @RequestParam() final List<Integer> idsSecurityaccount,
      @Parameter(description = "Cost basis method for all security accounts, omitted for the methods of the tenant") @RequestParam(required = false) final CostBasisMethod costBasisMethod) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(
        realizedGainReport.getRealizedGainGrandTotalByTenant(user.getIdTenant(), idsSecurityaccount, costBasisMethod),
        HttpStatus.OK);
  }

  @Operation(summary = "Returns the starting values of a tax year for the German tax return", description = """
      Only for a tenant that reports in euro and has the country Germany. It always covers the whole tenant: the
      security account ledgers are calculated by FIFO and need all of them. The result is no tax calculation, a sum a gap
      affects has no amount and a warning names the cause.""", tags = {
      Portfolio.TABNAME })
  @GetMapping(value = "/taxgermany/{taxYear}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GermanTaxYearReport> getTaxGermany(
      @Parameter(description = "Tax year, from 2018 to the current year", required = true) @PathVariable final int taxYear) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(germanTaxReportService.getReport(user.getIdTenant(), taxYear), HttpStatus.OK);
  }

  @Operation(summary = "Return of transaction costs including transaction tax per trading platform.", description = "In detail, the costs of each transaction are included. ", tags = {
      Portfolio.TABNAME })
  @GetMapping(value = "/transactioncost", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<TransactionCostGrandSummary> getTransactionCostGrandSummaryByTenant() {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(securityTransactionCostReport.getTransactionCostGrandSummary(user.getIdTenant()),
        HttpStatus.OK);
  }

  @Override
  protected UpdateCreateDeleteWithTenantJpaRepository<Portfolio> getUpdateCreateJpaRepository() {
    return portfolioJpaRepository;
  }

}
