package grafioschtrader.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.lang.reflect.InvocationTargetException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import grafiosch.BaseConstants;
import grafiosch.common.ClientClock;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.Auditable;
import grafiosch.entities.GNet;
import grafiosch.entities.GNetSupplierDetail;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.exceptions.ResourceNotFoundException;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetSupplierDetailJpaRepository;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.rest.UpdateCreateJpaRepository;
import grafiosch.rest.UpdateCreateResource;
import grafiosch.rest.helper.RestHelper;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafiosch.types.TaskTypeBase;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.defect.ConnectorCorrection;
import grafioschtrader.defect.ConnectorCorrectionResult;
import grafioschtrader.defect.SecurityEndService;
import grafioschtrader.dto.GTSecuritiyCurrencyExchange;
import grafioschtrader.dto.HisotryqouteLinearFilledSummary;
import grafioschtrader.dto.HistoryquoteFillGapsBounds;
import grafioschtrader.dto.HistoryquoteFillGapsParam;
import grafioschtrader.dto.InstrumentStatisticsResult;
import grafioschtrader.dto.SeasonalReturnsResult;
import grafioschtrader.dto.SecurityChartPdfRequest;
import grafioschtrader.dto.SecurityCurrencypairDerivedLinks;
import grafioschtrader.entities.GTNetSupplierDetailHist;
import grafioschtrader.entities.GTNetSupplierDetailLast;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.model.GTNetSupplierDetailWithSettings;
import grafioschtrader.gtnet.model.GTNetSupplierWithDetails;
import grafioschtrader.priceupdate.historyquote.HistoryquoteQualityService;
import grafioschtrader.report.pdf.SecurityChartPdfService;
import grafioschtrader.reports.SecruityTransactionsReport;
import grafioschtrader.reports.SecruityTransactionsReport.SecruityTransactionsReportOptions;
import grafioschtrader.reportviews.historyquotequality.HistoryquoteQualityGrouped;
import grafioschtrader.reportviews.historyquotequality.HistoryquoteQualityHead;
import grafioschtrader.reportviews.historyquotequality.HistoryquoteQualityIds;
import grafioschtrader.reportviews.historyquotequality.IHistoryquoteQualityWithSecurityProp;
import grafioschtrader.reportviews.securityaccount.SecurityOpenPositionPerSecurityaccount;
import grafioschtrader.reportviews.securitycurrency.SecurityDataProviderUrls;
import grafioschtrader.reportviews.transaction.SecurityTransactionSummary;
import grafioschtrader.repository.GTNetSupplierDetailHistJpaRepository;
import grafioschtrader.repository.GTNetSupplierDetailLastJpaRepository;
import grafioschtrader.repository.SecurityDerivedLinkJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.search.SecuritycurrencySearch;
import grafioschtrader.service.InstrumentLogoService;
import grafioschtrader.task.exec.GTNetExchangeSyncTask;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SeasonalPeriodType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping(RequestGTMappings.SECURITY_MAP)
@Tag(name = Security.TABNAME, description = """
    This is the controller for a security. The deletion of a security is not addressed via this resource. The deletion is done via the watchlist.""")
public class SecurityResource extends UpdateCreateResource<Security> {

  /**
   * Time after which the correction of connectors begins no further security. Saving one can ask several providers, and
   * a reverse proxy usually gives up a request after a minute.
   */
  private static final Duration CONNECTOR_CORRECTION_TIME = Duration.ofSeconds(15);

  private static final Logger log = LoggerFactory.getLogger(SecurityResource.class);

  @PersistenceContext
  private EntityManager entityManager;

  @Autowired
  private MessageSource messageSource;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private grafioschtrader.service.AlgoSecurityEligibility securityEligibility;

  @Autowired
  private SecruityTransactionsReport secruityTransactionsReport;

  @Autowired
  private SecurityChartPdfService securityChartPdfService;

  @Autowired
  private HistoryquoteQualityService historyquoteQuality;

  @Autowired
  private SecurityDerivedLinkJpaRepository securityDerivedLinkJpaRepository;

  @Autowired
  private GNetSupplierDetailJpaRepository gnetSupplierDetailJpaRepository;

  @Autowired
  private GTNetSupplierDetailHistJpaRepository gtNetSupplierDetailHistJpaRepository;

  @Autowired
  private GTNetSupplierDetailLastJpaRepository gtNetSupplierDetailLastJpaRepository;

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private InstrumentLogoService instrumentLogoService;

  @Autowired
  private SecurityEndService securityEndService;

  @Operation(summary = "Returns a security by its Id", description = "Only public securities and the user private security will be returned", tags = {
      Security.TABNAME })
  @GetMapping(value = "/{idSecuritycurrency}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Security> getSecurityByIdSecuritycurrency(@PathVariable final Integer idSecuritycurrency) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Security security = securityJpaRepository
        .findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency(idSecuritycurrency, user.getIdTenant());
    if (security != null) {
      security.setResolvedLogo(instrumentLogoService.resolve(security));
    }
    return new ResponseEntity<>(security, HttpStatus.OK);
  }

  @GetMapping(value = "/algounused/{idAlgoAssetclassSecurity}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<Security>> getSecuritiesByIdAssetclass(
      @PathVariable final Integer idAlgoAssetclassSecurity) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    List<Security> securities = securityJpaRepository.getUnusedSecurityForAlgo(user.getIdTenant(),
        idAlgoAssetclassSecurity);
    securities = securityEligibility.filterCandidates(user.getIdTenant(), idAlgoAssetclassSecurity, securities);
    return new ResponseEntity<>(securities, HttpStatus.OK);
  }

  @Operation(summary = "Returns unused securities from a watchlist for a custom category AlgoAssetclass", description = "For custom categories (name-based), any watchlist security can be assigned regardless of asset class", tags = {
      Security.TABNAME })
  @GetMapping(value = "/algounusedcustom/{idWatchlist}/{idAlgoAssetclassSecurity}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<Security>> getUnusedSecurityForAlgoCustom(@PathVariable final Integer idWatchlist,
      @PathVariable final Integer idAlgoAssetclassSecurity) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    List<Security> securities = securityJpaRepository.getUnusedSecurityForAlgoCustom(idWatchlist, user.getIdTenant(),
        idAlgoAssetclassSecurity);
    securities = securityEligibility.filterCandidates(user.getIdTenant(), idAlgoAssetclassSecurity, securities);
    return new ResponseEntity<>(securities, HttpStatus.OK);
  }

  @Operation(summary = "Returns the a list of security accounts which holds a certain security. Also the the security is included.", description = "Useful when choosing the security account for transactions on open positions", tags = {
      Security.TABNAME })
  @GetMapping(value = "/{idSecuritycurrency}/date/{dateString}/{before}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityOpenPositionPerSecurityaccount> getOpenPositionByIdSecuritycurrencyAndIdTenant(
      @Parameter(description = "The ID of security", required = true) @PathVariable final Integer idSecuritycurrency,
      @Parameter(description = "Date in format yyyyMMddHHmm for which the holdings requreid", required = true) @PathVariable final String dateString,
      @Parameter(description = "True if the holdins required before this existing transaction", required = true) @PathVariable final boolean before,
      @Parameter(description = "ID of transaction when exists otherwise null", required = true) @RequestParam(required = false) final Integer idTransaction,
      @Parameter(description = "ID of the open margin position", required = true) @RequestParam(required = false) final Integer idOpenMarginTransaction) {

    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    final SecurityOpenPositionPerSecurityaccount sopps = secruityTransactionsReport
        .getOpenPositionByIdTenantAndIdSecuritycurrency(user.getIdTenant(), idSecuritycurrency, dateString, before,
            idTransaction, idOpenMarginTransaction);
    return new ResponseEntity<>(sopps, HttpStatus.OK);
  }

  @Operation(summary = "Returns all securities of a watchlist which are tradable", description = "", tags = {
      Security.TABNAME })
  @GetMapping(value = "/watchlist/{idWatchlist}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<Security>> getTradableSecuritiesByTenantAndIdWatschlist(
      @PathVariable final Integer idWatchlist) {
    final List<Security> securities = securityJpaRepository.getTradableSecuritiesByTenantAndIdWatschlist(idWatchlist);
    return new ResponseEntity<>(securities, HttpStatus.OK);
  }

  /*
   * @GetMapping(value = "/active/{dateString}", produces = APPLICATION_JSON_VALUE) public
   * ResponseEntity<List<Security>> findActiveSecurityOrderByName(@PathVariable final String dateString) throws
   * ParseException { final List<Security> securities =
   * securityJpaRepository.findByActiveToDateGreaterThanEqualOrderByName( dateString); return new
   * ResponseEntity<>(securities, HttpStatus.OK); }
   */

  @Operation(summary = "Returns all connectors of data provider with it supported capabilities", description = """
      When gt.force.connector.match is set to 2 (frontend pre-filter), pass idStockexchange + assetclassType
      + specInvInstrument so the returned list excludes connectors that cannot serve the security being edited.""", tags = {
      Security.TABNAME })
  @GetMapping(value = "/feedConnectors", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<IFeedConnector>> getFeedConnectors(
      @Parameter(description = "Stock exchange id of the security being edited; used for the geo check") @RequestParam(required = false) Integer idStockexchange,
      @Parameter(description = "Asset class type of the security being edited") @RequestParam(required = false) AssetclassType assetclassType,
      @Parameter(description = "Special investment instrument of the security being edited") @RequestParam(required = false) SpecialInvestmentInstruments specInvInstrument) {
    return new ResponseEntity<>(
        securityJpaRepository.getFeedConnectors(false, idStockexchange, assetclassType, specInvInstrument),
        HttpStatus.OK);
  }

  @Operation(summary = "Returns data provider URLs for a security", description = "Returns URLs for intraday, historical, dividend, and split data providers", tags = {
      Security.TABNAME })
  @GetMapping(value = "/{idSecuritycurrency}/dataproviderurls", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityDataProviderUrls> getDataProviderUrls(
      @Parameter(description = "The ID of security", required = true) @PathVariable final Integer idSecuritycurrency) {
    SecurityDataProviderUrls urls = securityJpaRepository.getDataProviderUrls(idSecuritycurrency);
    return new ResponseEntity<>(urls, HttpStatus.OK);
  }

  @Operation(summary = "Replaces defective connectors of several securities or ends the securities", description = """
      Saves one security after the other through the normal update, with its checks, rights and limits, so that a user
      who may not edit a security creates a change request. A security that cannot be saved is reported and does not
      stop the others. The saves end after some seconds; the answer holds the securities reached until then, in the
      order of the request, and the client sends the others again.""", tags = { Security.TABNAME })
  @PutMapping(value = "/connectors", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<ConnectorCorrectionResult>> correctConnectors(
      @RequestBody @NotEmpty @Size(max = 1000) List<@Valid ConnectorCorrection> corrections) throws Exception {
    long endNanos = System.nanoTime() + CONNECTOR_CORRECTION_TIME.toNanos();
    List<ConnectorCorrectionResult> results = new ArrayList<>();
    for (ConnectorCorrection correction : corrections) {
      if (!results.isEmpty() && System.nanoTime() > endNanos) {
        break;
      }
      try {
        updateEntity(corrected(correction));
        results.add(new ConnectorCorrectionResult(correction.idSecuritycurrency(), null));
      } catch (SecurityException | LimitEntityTransactionException e) {
        // Concerns the user and not the security. The saved ones are reported first, the next request then fails.
        if (results.isEmpty()) {
          throw e;
        }
        break;
      } catch (Exception e) {
        results.add(new ConnectorCorrectionResult(correction.idSecuritycurrency(), reasonOf(e)));
      } finally {
        // Neither a failed save nor the state of the last security may influence the next one
        entityManager.clear();
      }
    }
    return ResponseEntity.ok(results);
  }

  /** The security as the client would send it: a copy of the stored one with the correction. */
  private Security corrected(ConnectorCorrection correction) {
    Integer idTenant = ((User) SecurityContextHolder.getContext().getAuthentication().getDetails()).getIdTenant();
    Security security = securityJpaRepository
        .findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency(correction.idSecuritycurrency(), idTenant);
    if (security == null) {
      throw new ResourceNotFoundException(correction.idSecuritycurrency());
    }
    entityManager.detach(security);
    if (correction.activeToDate() != null) {
      checkEnd(security, correction.activeToDate());
      security.setActiveToDate(correction.activeToDate());
    }
    if (correction.history() != null) {
      security.setIdConnectorHistory(correction.history().idConnector());
      security.setUrlHistoryExtend(correction.history().urlExtension());
    }
    if (correction.intraday() != null) {
      security.setIdConnectorIntra(correction.intraday().idConnector());
      security.setUrlIntraExtend(correction.intraday().urlExtension());
    }
    if (correction.dividend() != null) {
      security.setIdConnectorDividend(correction.dividend().idConnector());
      security.setUrlDividendExtend(correction.dividend().urlExtension());
    }
    return security;
  }

  /** The end of a security concerns all tenants, and whether one of them holds it is told to an administrator only. */
  private void checkEnd(Security security, LocalDate activeToDate) {
    if (!UserAccessHelper.isAdmin((User) SecurityContextHolder.getContext().getAuthentication().getDetails())) {
      throw new SecurityException(BaseConstants.RIGHTS_SECURITY_BREACH);
    }
    securityEndService.checkEnd(security, activeToDate);
  }

  private String reasonOf(Exception e) {
    Locale locale = RestHelper.getUserLocale();
    return switch (e) {
    case DataViolationException violation -> RestHelper.createValidationError(violation, messageSource).getFieldErrors()
        .stream().map(error -> error.getField() + ": " + error.getMessage()).collect(Collectors.joining(" "));
    case GeneralNotTranslatedWithArgumentsException general -> messageSource.getMessage(general.getMessageKey(),
        general.getArguments(), locale);
    case ResourceNotFoundException notFound -> messageSource.getMessage("entity.not.found",
        new Object[] { notFound.getId() }, locale);
    default -> {
      log.warn("The defects of a security could not be corrected", e);
      yield ExceptionUtils.getRootCauseMessage(e);
    }
    };
  }

  @Override
  protected UpdateCreateJpaRepository<Security> getUpdateCreateJpaRepository() {
    return securityJpaRepository;
  }

  // TODO not used yet
  @GetMapping(value = "/reloadhistoryquote/{idSecuritycurrency}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<String> reloadAsyncFullHistoryquote(@PathVariable final Integer idSecuritycurrency) {
    securityJpaRepository.reloadAsyncFullHistoryquoteExternal(idSecuritycurrency);
    return new ResponseEntity<>("Take many minutes", HttpStatus.OK);
  }

  @Operation(summary = "Returns whether the specified instrument is bound to its kind of stock exchange", description = """
      True when the instrument owns at least one history quote, one period entered by the user, or was traded at least
      once. The system created period of an instrument on a stock exchange without market value does not count on its
      own. The edit dialog uses it to decide whether the instrument may still be moved to a stock exchange of the other
      kind.
      """, tags = {
      Security.TABNAME })
  @GetMapping(value = "/{idSecuritycurrency}/stockexchangecategorylocked", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Boolean> isStockexchangeCategoryLocked(@PathVariable final Integer idSecuritycurrency) {
    return new ResponseEntity<>(securityJpaRepository.isStockexchangeCategoryLocked(idSecuritycurrency), HttpStatus.OK);
  }

  @Operation(summary = "Returns all transactions for specified security", description = "Chart is shown with split adjusted data, for that reason transactions data is also adjusted to match it charts historical data", tags = {
      Security.TABNAME })
  @GetMapping(value = "/tenantsecurity/{idSecuritycurrency}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityTransactionSummary> getTransactionsByIdTenantAndIdSecurity(
      @PathVariable final Integer idSecuritycurrency,
      @Parameter(description = "True if it is a chart, means adjust data", required = true) @RequestParam() final boolean forchart,
      @Parameter(description = "Optional cutoff date for transactions") @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) {

    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    final Set<SecruityTransactionsReportOptions> secruityTransactionsReportOptions = forchart
        ? EnumSet.of(SecruityTransactionsReportOptions.QUTATION_SPLIT_CORRECTION)
        : EnumSet.noneOf(SecruityTransactionsReportOptions.class);
    return new ResponseEntity<>(
        secruityTransactionsReport.getTransactionsByIdTenantAndIdSecurityAndClearSecurity(user.getIdTenant(),
            idSecuritycurrency, untilDate != null ? untilDate : LocalDate.now(), secruityTransactionsReportOptions),
        HttpStatus.OK);
  }

  @Operation(summary = "Returns the transactions for specified security in specified portfolio", description = "Chart is shown with split adjusted data, for that reason transactions data is also adjusted to match it charts historical data", tags = {
      Security.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfoliosecurity/{idSecuritycurrency}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityTransactionSummary> getTransactionsByIdPortfolioAndIdSecurity(
      @PathVariable final Integer idPortfolio, @PathVariable final Integer idSecuritycurrency,
      @Parameter(description = "True if it is a chart, means adjust data", required = true) @RequestParam() final boolean forchart,
      @Parameter(description = "Optional cutoff date for transactions") @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) {

    final Set<SecruityTransactionsReportOptions> secruityTransactionsReportOptions = forchart
        ? EnumSet.of(SecruityTransactionsReportOptions.QUTATION_SPLIT_CORRECTION)
        : EnumSet.noneOf(SecruityTransactionsReportOptions.class);
    return new ResponseEntity<>(
        secruityTransactionsReport.getTransactionsByIdPortfolioAndIdSecurityAndClearSecurity(idPortfolio,
            idSecuritycurrency, untilDate != null ? untilDate : LocalDate.now(), secruityTransactionsReportOptions),
        HttpStatus.OK);
  }

  @Operation(summary = "Returns the transactions for specified security in specified security account", description = "Chart is shown with split adjusted data, for that reason transactions data is also adjusted to match it charts historical data", tags = {
      Security.TABNAME })
  @GetMapping(value = "securityaccountsecurity/{idSecuritycurrency}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityTransactionSummary> getTransactionsByIdSecurityaccountsAndIdSecurity(
      @PathVariable final Integer idSecuritycurrency, @RequestParam() final List<Integer> idsSecurityaccount,
      @Parameter(description = "True if it is a chart, means adjust data", required = true) @RequestParam() final boolean forchart,
      @Parameter(description = "Optional cutoff date for transactions") @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) final LocalDate untilDate) {

    final Set<SecruityTransactionsReportOptions> secruityTransactionsReportOptions = forchart
        ? EnumSet.of(SecruityTransactionsReportOptions.QUTATION_SPLIT_CORRECTION)
        : EnumSet.noneOf(SecruityTransactionsReportOptions.class);
    return new ResponseEntity<>(
        secruityTransactionsReport.getTransactionsByIdSecurityaccountsAndIdSecurityAndClearSecurity(idsSecurityaccount,
            idSecuritycurrency, untilDate != null ? untilDate : LocalDate.now(), secruityTransactionsReportOptions),
        HttpStatus.OK);
  }

  @Operation(summary = "Options of the PDF of a time-series chart", description = """
      Paper formats, languages and number formats the dialog may offer; the same values are checked on generation.
      """, tags = { Security.TABNAME })
  @GetMapping(value = "/chart/pdf/options", produces = APPLICATION_JSON_VALUE)
  public SecurityChartPdfService.Options getChartPdfOptions() {
    return securityChartPdfService.options();
  }

  @Operation(summary = "Generate the PDF of a time-series chart", description = """
      The chart arrives as SVG, exactly as the user adjusted it on screen, together with the numbers at its transaction
      markers. The server places it on the page and adds the table of those transactions, which it reads itself in the
      scope the chart was opened for. The SVG is checked strictly before it is rendered.
      """, tags = { Security.TABNAME })
  @PostMapping(value = "/chart/pdf", consumes = APPLICATION_JSON_VALUE)
  public void getChartPdf(@Valid @RequestBody final SecurityChartPdfRequest request, final HttpServletResponse response)
      throws Exception {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    final SecurityChartPdfService.Result result = securityChartPdfService.generate(user.getIdTenant(), request,
        ClientClock.today());
    final String encoded = URLEncoder.encode(result.filename(), StandardCharsets.UTF_8).replace("+", "%20");
    response.setContentType("application/pdf");
    response.setHeader("Cache-Control", "no-store");
    response.setHeader("Content-Disposition", "attachment; filename=\""
        + result.filename().replaceAll("[^\\x20-\\x7E]", "_") + "\"; filename*=UTF-8''" + encoded);
    response.setContentLength(result.bytes().length);
    response.getOutputStream().write(result.bytes());
  }

  @Operation(summary = "Searches securities by a search criteria", description = "", tags = { Security.TABNAME })
  @GetMapping(value = "/search", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<Security>> searchByCriteria(final SecuritycurrencySearch securitycurrencySearch) {
    return new ResponseEntity<>(securityJpaRepository.searchByCriteria(securitycurrencySearch), HttpStatus.OK);
  }

  @Operation(summary = "Returns the completeness summary of historical EOD data", description = "Securities are not included", tags = {
      Security.TABNAME })
  @GetMapping(value = "/historyquotequality", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<HistoryquoteQualityHead> getHistoryquoteQualityHead(
      @Parameter(description = "Data is grouped by stockexchange or connector", required = true) @RequestParam() final HistoryquoteQualityGrouped groupedBy) {
    return new ResponseEntity<>(securityJpaRepository.getHistoryquoteQualityHead(groupedBy), HttpStatus.OK);
  }

  @Operation(summary = "Returns the completeness summary of historical EOD data", description = "", tags = {
      Security.TABNAME })
  @GetMapping(value = "/historyquotequalityids", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<IHistoryquoteQualityWithSecurityProp>> getHistoryquoteQualityByIds(
      final HistoryquoteQualityIds hqi) {
    return new ResponseEntity<>(securityJpaRepository.getHistoryquoteQualityByIds(hqi.idConnectorHistory,
        hqi.idStockexchange, hqi.categoryType, hqi.specialInvestmentInstrument), HttpStatus.OK);
  }

  @Operation(summary = "Some historical quotes of a specified security may missing some days. The missing days are determined using the trading calendar and filled with data.", description = "The gap/s is filled linar up to the date chosen by the user", tags = {
      Security.TABNAME })
  @PostMapping(value = "/{idSecuritycurreny}/fillgapes", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<HisotryqouteLinearFilledSummary> fillHistoryquoteGapsLinear(
      @PathVariable() Integer idSecuritycurreny,
      @Parameter(description = "End date of the filling and the handling of existing weekend quotes", required = true) @Valid @RequestBody final HistoryquoteFillGapsParam fillGapsParam) {
    return new ResponseEntity<>(historyquoteQuality.fillHistoryquoteGapsLinear(idSecuritycurreny, fillGapsParam),
        HttpStatus.OK);
  }

  @Operation(summary = "Returns the date boundaries the linear gap filling offers for a specified security", description = "Delivers the selectable range, the proposed end date and whether the trading calendar of the exchange lags behind", tags = {
      Security.TABNAME })
  @GetMapping(value = "/{idSecuritycurreny}/fillgapsbounds", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<HistoryquoteFillGapsBounds> getFillGapsBounds(@PathVariable() Integer idSecuritycurreny) {
    return new ResponseEntity<>(historyquoteQuality.getFillGapsBounds(idSecuritycurreny), HttpStatus.OK);
  }

  @Operation(summary = "Return of annual return over specified periods.", description = "The result in currency of the instrument and the main currency of the client.", tags = {
      Security.TABNAME })
  @GetMapping(value = "/{idSecuritycurrency}/securitystatistics", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<InstrumentStatisticsResult> getAnnualisedPerformance(
      @PathVariable final Integer idSecuritycurrency,
      @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) final LocalDate dateFrom,
      @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate dateTo)
      throws IllegalAccessException, InvocationTargetException, NoSuchMethodException {
    return new ResponseEntity<>(
        securityJpaRepository.getSecurityStatisticsReturnResult(idSecuritycurrency, dateFrom, dateTo), HttpStatus.OK);
  }

  @Operation(summary = "Seasonality heat map: period returns by year and month or quarter.", description = """
      Returns a matrix of period returns (rows = years, columns = months or quarters) plus an annual-return column and
      per-column statistics for a security or currency pair. The result carries capability flags telling the client
      whether the dividend and currency toggles apply to this instrument.""", tags = { Security.TABNAME })
  @GetMapping(value = "/{idSecuritycurrency}/seasonalreturns", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SeasonalReturnsResult> getSeasonalReturns(@PathVariable final Integer idSecuritycurrency,
      @RequestParam(required = false, defaultValue = "MONTHLY") final SeasonalPeriodType periodType,
      @RequestParam(required = false, defaultValue = "false") final boolean includeDividends,
      @RequestParam(required = false, defaultValue = "false") final boolean inTenantCurrency) {
    return new ResponseEntity<>(
        securityJpaRepository.getSeasonalReturns(idSecuritycurrency, periodType, includeDividends, inTenantCurrency),
        HttpStatus.OK);
  }

  @Operation(summary = "For a derived instrument it returns base instruments", description = "", tags = {
      Security.TABNAME })
  @GetMapping(value = "/{idSecuritycurrency}/derivedlinks", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SecurityCurrencypairDerivedLinks> getDerivedInstrumensLinksForSecurity(
      @PathVariable final Integer idSecuritycurrency) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(
        securityDerivedLinkJpaRepository.getDerivedInstrumentsLinksForSecurity(idSecuritycurrency, user.getIdTenant()),
        HttpStatus.OK);
  }

  @Override
  protected boolean hasRightsForEditingEntity(User user, Security newEntity, Security existingEntity,
      Auditable parentEntity) {
    return securityJpaRepository.checkUserCanChangeDerivedFields(user, newEntity, existingEntity);
  }

  @Operation(summary = """
      Returns a name if the task works at the level of an entity. This allows a name for the ID to be displayed
      in the user interface as a tooltip, for example.""", description = "", tags = { Security.TABNAME })
  @GetMapping(value = "/tooltip", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Map<Integer, String>> getSecurityCurrencyPairInfo() {
    return new ResponseEntity<>(securityJpaRepository.getSecurityCurrencyPairInfo(), HttpStatus.OK);
  }

  // ==================== GTNet Exchange Endpoints ====================

  @Operation(summary = "Returns securities with GTNet exchange configuration", description = """
      Returns the securities with their GTNet exchange fields and the IDs of the securities that have supplier
      details. A private security belongs to a single tenant and is never exchanged with a peer, so it is not part of
      the list.""", tags = { Security.TABNAME })
  @GetMapping(value = "/gtnetexchange", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GTSecuritiyCurrencyExchange<Security>> getSecuritiesWithGTNetExchange(
      @RequestParam(defaultValue = "true") boolean activeOnly) {
    List<Security> securities = activeOnly
        ? securityJpaRepository.findByActiveToDateAfterAndIsinIsNotNullAndIdTenantPrivateIsNull(LocalDate.now())
        : securityJpaRepository.findByIsinIsNotNullAndIdTenantPrivateIsNull();

    GTSecuritiyCurrencyExchange<Security> result = new GTSecuritiyCurrencyExchange<>();
    result.securitiescurrenciesList = securities;

    // Get IDs of securities that have supplier details
    List<Integer> allIds = securities.stream().map(Security::getIdSecuritycurrency).collect(Collectors.toList());
    result.idSecuritycurrenies = gnetSupplierDetailJpaRepository.findIdEntityWithDetails(allIds);

    return new ResponseEntity<>(result, HttpStatus.OK);
  }

  @Operation(summary = "Batch updates GTNet exchange fields for securities", description = """
      Updates the gtNetLastpriceRecv, gtNetHistoricalRecv, gtNetLastpriceSend and gtNetHistoricalSend fields for
      multiple securities. The flags are shared data, so the caller must hold the ordinary editing rights of every
      security in the list: an administrator and a user with the extended editing right may change any security,
      everybody else only the securities they created themselves.""", tags = { Security.TABNAME })
  @PostMapping(value = "/gtnetexchange/batch", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<Security>> batchUpdateSecuritiesGTNetExchange(@RequestBody List<Security> securities) {
    return new ResponseEntity<>(securityJpaRepository.batchUpdateGTNetExchange(securities), HttpStatus.OK);
  }

  @Operation(summary = "Returns supplier details for a security", description = "Returns information about which GTNet suppliers can provide price data for this security, including quality settings", tags = {
      Security.TABNAME })
  @GetMapping(value = "/{idSecuritycurrency}/gtnetexchange/supplierdetails", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<GTNetSupplierWithDetails>> getSecuritySupplierDetails(
      @PathVariable Integer idSecuritycurrency) {
    return new ResponseEntity<>(buildSupplierWithDetails(idSecuritycurrency), HttpStatus.OK);
  }

  private List<GTNetSupplierWithDetails> buildSupplierWithDetails(Integer idSecuritycurrency) {
    List<GNetSupplierDetail> details = gnetSupplierDetailJpaRepository.findAll().stream()
        .filter(d -> idSecuritycurrency.equals(d.getIdEntity())).collect(Collectors.toList());

    // Batch-load child settings
    List<Integer> detailIds = details.stream().map(GNetSupplierDetail::getIdGNetSupplierDetail)
        .collect(Collectors.toList());
    Map<Integer, GTNetSupplierDetailHist> histMap = detailIds.isEmpty() ? Map.of()
        : gtNetSupplierDetailHistJpaRepository.findByIdGNetSupplierDetailIn(detailIds).stream()
            .collect(Collectors.toMap(GTNetSupplierDetailHist::getIdGNetSupplierDetail, h -> h));
    Map<Integer, GTNetSupplierDetailLast> lastMap = detailIds.isEmpty() ? Map.of()
        : gtNetSupplierDetailLastJpaRepository.findByIdGNetSupplierDetailIn(detailIds).stream()
            .collect(Collectors.toMap(GTNetSupplierDetailLast::getIdGNetSupplierDetail, l -> l));

    // Group by GTNet (supplier)
    Map<Integer, List<GNetSupplierDetail>> byGtNet = details.stream().filter(d -> d.getGnetConfig() != null)
        .collect(Collectors.groupingBy(d -> d.getGnetConfig().getIdGNet()));

    List<GTNetSupplierWithDetails> result = new ArrayList<>();
    for (Map.Entry<Integer, List<GNetSupplierDetail>> entry : byGtNet.entrySet()) {
      GNet gnet = gnetJpaRepository.findById(entry.getKey()).orElse(null);
      if (gnet != null) {
        List<GTNetSupplierDetailWithSettings> detailsWithSettings = entry
            .getValue().stream().map(d -> new GTNetSupplierDetailWithSettings(d,
                histMap.get(d.getIdGNetSupplierDetail()), lastMap.get(d.getIdGNetSupplierDetail())))
            .collect(Collectors.toList());
        result.add(new GTNetSupplierWithDetails(gnet, detailsWithSettings));
      }
    }

    return result;
  }

  @Operation(summary = "Triggers GTNet exchange sync", description = "Creates a background task to sync GTNet exchange configurations with GTNet peers. "
      + "Use fullRecreation=true to recreate all supplier details, or false (default) for incremental sync. "
      + "Requires ROLE_ADMIN and refuses a second sync while one is still waiting.", tags = { Security.TABNAME })
  @PostMapping(value = "/gtnetexchange/triggersync", produces = APPLICATION_JSON_VALUE)
  @PreAuthorize("hasRole('ADMIN')")
  public ResponseEntity<Void> triggerGTNetExchangeSync(@RequestParam(defaultValue = "false") boolean fullRecreation) {
    // Two guards, because this mapping writes task_data_change from a URL that the ADMIN matcher on
    // TASK_DATA_CHANGE_MAP does not cover. Without the role every authenticated user could enqueue tasks through it,
    // and without the waiting check a single user could enqueue an unbounded number of identical ones - the table has
    // no unique index. The shape follows GTNetSecurityImpHeadJpaRepositoryImpl.queueImportJobIfNotExists.
    if (taskDataChangeJpaRepository.existsByIdTaskAndProgressStateType(TaskTypeBase.GTNET_EXCHANGE_SYNC.getValue(),
        ProgressStateType.PROG_WAITING.getValue())) {
      return new ResponseEntity<>(HttpStatus.CONFLICT);
    }
    Integer modeId = fullRecreation ? GTNetExchangeSyncTask.FULL_RECREATION_MODE
        : GTNetExchangeSyncTask.INCREMENTAL_MODE;
    taskDataChangeJpaRepository.save(new TaskDataChange(TaskTypeBase.GTNET_EXCHANGE_SYNC,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), modeId, GTNetExchangeSyncTask.SYNC_MODE_ENTITY));
    return new ResponseEntity<>(HttpStatus.OK);
  }

}
