package grafioschtrader.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.text.ParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
import grafiosch.entities.GNet;
import grafiosch.entities.GNetSupplierDetail;
import grafiosch.entities.User;
import grafiosch.exceptions.ResourceNotFoundException;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetSupplierDetailJpaRepository;
import grafiosch.rest.UpdateCreateJpaRepository;
import grafiosch.rest.UpdateCreateResource;
import grafiosch.service.DailyLimitService;
import grafiosch.service.EntityLimitService;
import grafiosch.types.OperationType;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.defect.ConnectorCorrection;
import grafioschtrader.defect.ConnectorCorrectionResult;
import grafioschtrader.dto.CrossRateRequest;
import grafioschtrader.dto.CrossRateResponse;
import grafioschtrader.dto.GTSecuritiyCurrencyExchange;
import grafioschtrader.dto.ISecuritycurrencyIdDateClose;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.GTNetSupplierDetailHist;
import grafioschtrader.entities.GTNetSupplierDetailLast;
import grafioschtrader.gtnet.model.GTNetSupplierDetailWithSettings;
import grafioschtrader.gtnet.model.GTNetSupplierWithDetails;
import grafioschtrader.reportviews.currencypair.CurrencypairWithHistoryquote;
import grafioschtrader.reportviews.currencypair.CurrencypairWithTransaction;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.GTNetSupplierDetailHistJpaRepository;
import grafioschtrader.repository.GTNetSupplierDetailLastJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.search.SecuritycurrencySearch;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping(RequestGTMappings.CURRENCYPAIR_MAP)
@Tag(name = Currencypair.TABNAME, description = "Controller for the currency pair")
public class CurrencypairResource extends UpdateCreateResource<Currencypair> {

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private ConnectorCorrectionService connectorCorrectionService;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private TransactionJpaRepository transactionJpaRepository;

  @Autowired
  private GNetSupplierDetailJpaRepository gnetSupplierDetailJpaRepository;

  @Autowired
  private GTNetSupplierDetailHistJpaRepository gtNetSupplierDetailHistJpaRepository;

  @Autowired
  private GTNetSupplierDetailLastJpaRepository gtNetSupplierDetailLastJpaRepository;

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private DailyLimitService dailyLimitService;

  @Autowired
  private EntityLimitService entityLimitService;

  @Operation(summary = "Get currency pair by security currency ID", description = """
      Retrieves a currency pair associated with the given currency ID. Returns null if no matching currency pair is found.
      """, tags = {
      Currencypair.TABNAME })
  @GetMapping(value = "/{idSecuritycurrency}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Currencypair> getCurrencypairByIdSecuritycurrency(
      @PathVariable final Integer idSecuritycurrency) {
    return new ResponseEntity<>(currencypairJpaRepository.findById(idSecuritycurrency).orElse(null), HttpStatus.OK);
  }

  @Operation(summary = "Returns all currency pairs", description = "", tags = { Currencypair.TABNAME })
  @GetMapping(produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<Currencypair>> getAllCurrencypairs() {
    return new ResponseEntity<>(currencypairJpaRepository.findAll(), HttpStatus.OK);
  }

  @Operation(summary = "Replaces defective connectors of several currency pairs", description = """
      Saves one currency pair after the other through the normal update, with its checks, rights and limits. Works like
      the same request for securities, but only the price connectors of a currency pair can be replaced; everything
      else is ignored.""", tags = { Currencypair.TABNAME })
  @PutMapping(value = "/connectors", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<ConnectorCorrectionResult>> correctConnectors(
      @RequestBody @NotEmpty @Size(max = 1000) List<@Valid ConnectorCorrection> corrections) throws Exception {
    return ResponseEntity.ok(connectorCorrectionService.saveAll(corrections, correction -> {
      Currencypair stored = currencypairJpaRepository.findById(correction.idSecuritycurrency())
          .orElseThrow(() -> new ResourceNotFoundException(correction.idSecuritycurrency()));
      updateEntity(connectorCorrectionService.withPriceConnectors(stored, correction));
    }));
  }

  @Operation(summary = "Return of an existing or newly created currency pair.", description = "If the currency pair does not exist yet, it will be created. Possibly helpful for transactions.", tags = {
      Currencypair.TABNAME })
  @GetMapping(value = "/{baseCurrency}/{quoteCurrency}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Currencypair> findOrCreateCurrencypairByFromAndToCurrency(
      @Parameter(description = "Base currency as three-letter ISO currency code", required = true) @PathVariable final String baseCurrency,
      @Parameter(description = "Quote currency as three-letter ISO currency code", required = true) @PathVariable final String quoteCurrency) {
    Currencypair currencypair = currencypairJpaRepository.findByFromCurrencyAndToCurrency(baseCurrency, quoteCurrency);
    if (currencypair == null) {
      final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
      checkCurrencypairCreateLimits(user);
      currencypair = currencypairJpaRepository.findOrCreateCurrencypairByFromAndToCurrency(baseCurrency, quoteCurrency,
          true);
      dailyLimitService.log(user.getIdUser(), Currencypair.class.getSimpleName(), OperationType.ADD, 1);
    }
    return new ResponseEntity<>(currencypair, HttpStatus.OK);
  }

  /**
   * Charges a currency pair created through this GET mapping the same budget the generic {@code POST /api/currencypair}
   * consumes: today's {@code DAY_CUD|Currencypair} unit and the lifetime {@code MAX|Currencypair} of the creator. A
   * mapping that writes a row is a create, whichever HTTP verb it carries, and without this the endpoint is a bypass of
   * both caps.
   *
   * <p>
   * The check sits here and not in {@code CurrencypairJpaRepositoryImpl.createNonExistingCurrencypair} on purpose. That
   * method is also reached from transaction import, cash account create, standing order resolve, tenant and portfolio
   * currency change and the holdings rebuild. A budget there would fail a legitimate import halfway through on a
   * currency the user never asked for, which is a worse outcome than the bypass it would close: the currency codes are
   * validated by {@code @ValidCurrencyCode} before insert, so the reachable row count is the ISO times crypto cross
   * product rather than unbounded.
   * </p>
   *
   * @param user the acting user, whose daily counter and creator count are consulted
   * @throws SecurityException when the lifetime cap of the creator is reached
   */
  private void checkCurrencypairCreateLimits(User user) {
    dailyLimitService.check(user, Currencypair.class.getSimpleName(), 1);
    if (!entityLimitService.fitsWithinLimit(user, LimitKeyConfig.KEY_CURRENCYPAIR, null, 1)) {
      throw new SecurityException(BaseConstants.LIMIT_SECURITY_BREACH);
    }
  }

  @Operation(summary = "Get currency pair with the most recent historical quote up to a given date", description = """
      Retrieves a currency pair based on the provided base and quote currency codes, along with the most
      recent available closing price on or before the specified date.
      The historical quote is determined using the latest available date (MAX(date)) less than or equal
      to the given date from historical quote data. If no matching currency pair is found, only null
      quote data is returned.""", tags = { Currencypair.TABNAME })
  @GetMapping(value = "/{baseCurrency}/{quoteCurrency}/{dateString}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<CurrencypairWithHistoryquote> getCurrencypairWithHistoryquoteByIdSecuritycurrencyAndDate(
      @PathVariable final String baseCurrency, @PathVariable final String quoteCurrency,
      @PathVariable final String dateString) throws ParseException {
    ISecuritycurrencyIdDateClose historyquote = null;
    final Currencypair currencypair = this.currencypairJpaRepository.findByFromCurrencyAndToCurrency(baseCurrency,
        quoteCurrency);
    if (currencypair != null) {
      historyquote = historyquoteJpaRepository.getCertainOrOlderDayInHistorquoteByIdSecuritycurrency(
          currencypair.getIdSecuritycurrency(), dateString, false);
    }
    final CurrencypairWithHistoryquote currencypairWithHistoryquote = new CurrencypairWithHistoryquote(currencypair,
        historyquote);
    return new ResponseEntity<>(currencypairWithHistoryquote, HttpStatus.OK);
  }

  @Operation(summary = "Returns all connectors of data provider with it supported capabilities", description = """
      When gt.force.connector.match is set to 2 (frontend pre-filter), pass assetclassType=CURRENCY_PAIR and
      specInvInstrument=FOREX (or CFD for crypto pairs) so the returned list excludes connectors that cannot
      serve the currency pair being edited.""", tags = { Currencypair.TABNAME })
  @GetMapping(value = "/feedConnectors", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<IFeedConnector>> getFeedConnectors(
      @Parameter(description = "Asset class type; pass CURRENCY_PAIR for currency pairs") @RequestParam(required = false) AssetclassType assetclassType,
      @Parameter(description = "Special investment instrument; pass FOREX for fiat pairs, CFD for crypto pairs") @RequestParam(required = false) SpecialInvestmentInstruments specInvInstrument) {
    return new ResponseEntity<>(
        currencypairJpaRepository.getFeedConnectors(true, null, assetclassType, specInvInstrument), HttpStatus.OK);
  }

  /*
   * // NOT USED
   *
   * @GetMapping(value = "/usedCurrencypairs", produces = APPLICATION_JSON_VALUE) public
   * ResponseEntity<List<Currencypair>> getUsedCurrencypairs() { return new
   * ResponseEntity<>(currencypairJpaRepository.getAllUsedCurrencypairs(), HttpStatus.OK); }
   */

  @Override
  protected UpdateCreateJpaRepository<Currencypair> getUpdateCreateJpaRepository() {
    return currencypairJpaRepository;
  }

  @Operation(summary = "Searches securities by a search criteria", description = "", tags = { Currencypair.TABNAME })
  @GetMapping(value = "/search", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<Currencypair>> searchByCriteria(final SecuritycurrencySearch securitycurrencySearch) {
    return new ResponseEntity<>(currencypairJpaRepository.searchByCriteria(securitycurrencySearch), HttpStatus.OK);
  }

  @Operation(summary = "Get required currency pairs for cross rate calculation", description = """
      Returns all necessary currency pairs and their latest close prices for converting
      security currencies via the tenant’s main currency. Supports indirect paths with
      up to three currencies.""", tags = { Currencypair.TABNAME })
  @GetMapping(value = "/crossrate", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<CrossRateResponse> getCurrencypairForCrossRate(final CrossRateRequest crossRateRequest) {
    return new ResponseEntity<>(currencypairJpaRepository.getCurrencypairForCrossRate(crossRateRequest), HttpStatus.OK);
  }

  ////////////////////////////////////////////////////////////
  // User depended Request
  ////////////////////////////////////////////////////////////
  @Operation(summary = "Gel all used currency pairs in transactions. That means currency pairs which werse used in all transactions.", description = "A client could merge transactions with this currencypairs", tags = {
      Currencypair.TABNAME })
  @GetMapping(value = "/tenant", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<Currencypair>> getCurrencypairInTransactionByTenant() {
    final Integer idTenant = ((User) SecurityContextHolder.getContext().getAuthentication().getDetails()).getIdTenant();
    return new ResponseEntity<>(currencypairJpaRepository.getCurrencypairInTransactionByTenant(idTenant),
        HttpStatus.OK);
  }

  @Operation(summary = "Returns all transactions for a certain currency pair of a tenant.", description = "", tags = {
      Currencypair.TABNAME })
  @GetMapping(value = "/tenant/{idCurrencypair}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<CurrencypairWithTransaction> findOrCreateCurrencypairByFromAndToCurrency(
      @PathVariable final Integer idCurrencypair,
      @Parameter(description = "True it will add some transactions", required = true) @RequestParam() final boolean forchart) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(
        transactionJpaRepository.getTransactionForCurrencyPair(user.getIdTenant(), idCurrencypair, forchart),
        HttpStatus.OK);
  }

  @Operation(summary = "Get currency pairs used in transactions of a portfolio", description = """
      Returns all currency pairs that have been involved in transactions within the specified portfolio,
      filtered by the tenant associated with the current authenticated user.
      The response includes only those currency pairs that are actually used in transactions and
      belong to the portfolio identified by the provided ID.
      """, tags = { Currencypair.TABNAME })
  @GetMapping(value = "/{idPortfolio}/portfolio", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<Currencypair>> getTransactionCurrencypairsByPortfolioId(
      @PathVariable final Integer idPortfolio) {
    final Integer idTenant = ((User) SecurityContextHolder.getContext().getAuthentication().getDetails()).getIdTenant();
    return new ResponseEntity<>(
        currencypairJpaRepository.getCurrencypairInTransactionByPortfolioId(idPortfolio, idTenant), HttpStatus.OK);
  }

  // ==================== GTNet Exchange Endpoints ====================

  @Operation(summary = "Returns currency pairs with GTNet exchange configuration", description = "Returns all currency pairs with their GTNet exchange fields and IDs of currency pairs that have supplier details", tags = {
      Currencypair.TABNAME })
  @GetMapping(value = "/gtnetexchange", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GTSecuritiyCurrencyExchange<Currencypair>> getCurrencypairsWithGTNetExchange() {
    List<Currencypair> currencypairs = currencypairJpaRepository.findAll();

    GTSecuritiyCurrencyExchange<Currencypair> result = new GTSecuritiyCurrencyExchange<>();
    result.securitiescurrenciesList = currencypairs;

    // Get IDs of currency pairs that have supplier details
    List<Integer> allIds = currencypairs.stream().map(Currencypair::getIdSecuritycurrency).collect(Collectors.toList());
    result.idSecuritycurrenies = gnetSupplierDetailJpaRepository.findIdEntityWithDetails(allIds);

    return new ResponseEntity<>(result, HttpStatus.OK);
  }

  @Operation(summary = "Batch updates GTNet exchange fields for currency pairs", description = """
      Updates the gtNetLastpriceRecv, gtNetHistoricalRecv, gtNetLastpriceSend and gtNetHistoricalSend fields for
      multiple currency pairs. The flags are shared data, so the caller must hold the ordinary editing rights of every
      currency pair in the list: an administrator and a user with the extended editing right may change any currency
      pair, everybody else only the currency pairs they created themselves.""", tags = { Currencypair.TABNAME })
  @PostMapping(value = "/gtnetexchange/batch", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<Currencypair>> batchUpdateCurrencypairsGTNetExchange(
      @RequestBody List<Currencypair> currencypairs) {
    return new ResponseEntity<>(currencypairJpaRepository.batchUpdateGTNetExchange(currencypairs), HttpStatus.OK);
  }

  @Operation(summary = "Returns supplier details for a currency pair", description = "Returns information about which GTNet suppliers can provide price data for this currency pair, including quality settings", tags = {
      Currencypair.TABNAME })
  @GetMapping(value = "/{idSecuritycurrency}/gtnetexchange/supplierdetails", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<GTNetSupplierWithDetails>> getCurrencypairSupplierDetails(
      @PathVariable Integer idSecuritycurrency) {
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

    return new ResponseEntity<>(result, HttpStatus.OK);
  }

}
