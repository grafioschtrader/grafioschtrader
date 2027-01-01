package grafioschtrader.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.io.IOException;
import java.text.ParseException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import grafiosch.entities.Auditable;
import grafiosch.entities.User;
import grafiosch.rest.UpdateCreateJpaRepository;
import grafioschtrader.dto.DeleteHistoryquotesSuccess;
import grafioschtrader.dto.HistoryquoteChartResponse;
import grafioschtrader.dto.HistoryquoteDeleteBounds;
import grafioschtrader.dto.HistoryquotesWithMissings;
import grafioschtrader.dto.IDateAndClose;
import grafioschtrader.dto.ISecuritycurrencyIdDateClose;
import grafioschtrader.dto.SupportedCSVFormat;
import grafioschtrader.dto.SupportedCSVFormat.SupportedCSVFormats;
import grafioschtrader.dto.UploadHistoryquotesSuccess;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.priceupdate.historyquote.HistoryquoteImport;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.service.HistoryquoteReadLimitService;
import grafioschtrader.ta.TaFormDefinition;
import grafioschtrader.ta.TaIndicatorHelper;
import grafioschtrader.ta.TaIndicators;
import grafioschtrader.ta.TaTraceIndicatorData;
import grafioschtrader.ta.indicator.model.BollingerInput;
import grafioschtrader.ta.indicator.model.MacdInputPeriod;
import grafioschtrader.ta.indicator.model.ShortMediumInputPeriod;
import grafioschtrader.ta.indicator.model.ShortMediumLongInputPeriod;
import grafioschtrader.types.HistoryquoteCreateType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping(RequestGTMappings.HISTORYQUOTE_MAP)
@Tag(name = Historyquote.TABNAME, description = "Controller for historyquote")
public class HistoryquoteResource extends HistoryquoteResourceBase<Historyquote> {

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private HistoryquoteReadLimitService historyquoteReadLimitService;

  @Autowired
  private ObjectMapper jacksonObjectMapper;

  @Autowired
  private Validator validator;

  @Operation(summary = "Returns youngest close price before a specified date", description = "", tags = {
      Historyquote.TABNAME })
  @GetMapping(value = "/{idSecuritycurrency}/{dateString}/{asTraded}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<ISecuritycurrencyIdDateClose> getIdSecurityAndCertainOrOlderDay(
      @Parameter(description = "Id of security or currency pair", required = true) @PathVariable final Integer idSecuritycurrency,
      @Parameter(description = "Date as string in format yyyymmdd", required = true) @PathVariable final String dateString,
      @Parameter(description = "Price at that time when true otherweise adjusted price", required = true) @PathVariable final boolean asTraded)
      throws ParseException {
    historyquoteReadLimitService.assertReadAllowed(idSecuritycurrency);
    return new ResponseEntity<>(historyquoteJpaRepository.getCertainOrOlderDayInHistorquoteByIdSecuritycurrency(
        idSecuritycurrency, dateString, asTraded), HttpStatus.OK);
  }

  @Operation(summary = "Returns historyquotes with its summary of missing quotes", description = "Missing prices were determined based on the trading calendar.", tags = {
      Historyquote.TABNAME })
  @GetMapping(value = "/securitycurrency/{idSecuritycurrency}", produces = APPLICATION_JSON_VALUE)
  public <S extends Securitycurrency<S>> ResponseEntity<HistoryquotesWithMissings<S>> getHistoryqoutesByIdSecuritycurrency(
      @Parameter(description = "Id of security or currency pair", required = true) @PathVariable final Integer idSecuritycurrency,
      @Parameter(description = "True if it is a currency pair", required = true) @RequestParam() final boolean isCurrencypair)
      throws InterruptedException, ExecutionException {
    historyquoteReadLimitService.assertReadAllowed(idSecuritycurrency);
    return new ResponseEntity<>(
        historyquoteJpaRepository.getHistoryqoutesByIdSecuritycurrencyWithMissing(idSecuritycurrency, isCurrencypair),
        HttpStatus.OK);
  }

  @Operation(summary = "Return the close prices of a security or currency pair", description = "Includes only date and close price", tags = {
      Historyquote.TABNAME })
  @GetMapping(value = "/securitycurrency/{idSecuritycurrency}/dateclose", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<IDateAndClose>> getDateCloseByIdSecuritycurrency(
      @Parameter(description = "Id of security or currency pair", required = true) @PathVariable final Integer idSecuritycurrency) {
    historyquoteReadLimitService.assertReadAllowed(idSecuritycurrency);
    return new ResponseEntity<>(historyquoteJpaRepository.getHistoryquoteDateClose(idSecuritycurrency), HttpStatus.OK);
  }

  @Operation(summary = "Returns chart data for a security or currency pair", description = """
      Returns historical quote data optimized for chart rendering. Automatically selects between OHLC
      (Open-High-Low-Close) data and simple date/close data based on availability. The response includes
      an ohlcAvailable flag to indicate whether candlestick and OHLC charts can be displayed. With includeDividends
      the prices of a dividend-capable security contain the reinvested gross dividends.""", tags = {
      Historyquote.TABNAME })
  @GetMapping(value = "/securitycurrency/{idSecuritycurrency}/forchart", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<HistoryquoteChartResponse> getHistoryquoteForChart(
      @Parameter(description = "Id of security or currency pair", required = true) @PathVariable final Integer idSecuritycurrency,
      @Parameter(description = "True for the total return series, dividends reinvested") @RequestParam(defaultValue = "false") final boolean includeDividends) {
    historyquoteReadLimitService.assertReadAllowed(idSecuritycurrency);
    return new ResponseEntity<>(historyquoteJpaRepository.getHistoryquoteForChart(idSecuritycurrency, includeDividends),
        HttpStatus.OK);
  }

  @Operation(summary = "Returns the meta data model for all tecnical indicators like SMA, EMA ", description = "May be used to for the UI to build a dynamic form", tags = {
      Historyquote.TABNAME })
  @GetMapping(value = "/alltaforms", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Map<TaIndicators, TaFormDefinition>> getAllTaForms() {
    return new ResponseEntity<>(TaIndicatorHelper.getTaFormMap(), HttpStatus.OK);
  }

  @Operation(summary = "Returns requested data for a tecnical indicator like SMA, EMA ", description = "", tags = {
      Historyquote.TABNAME })
  @PostMapping(value = "/{idSecuritycurrency}/taindicator/{taIndicator}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<TaTraceIndicatorData>> getTaWithShortMediumLongInputPeriod(
      @PathVariable final Integer idSecuritycurrency,
      @Parameter(description = "The required tecnical indicator", required = true) @PathVariable final TaIndicators taIndicator,
      @Parameter(description = "True to calculate on the total return series, as drawn with dividends included") @RequestParam(defaultValue = "false") final boolean includeDividends,
      @RequestBody String dynamicModel) throws IOException {
    historyquoteReadLimitService.assertReadAllowed(idSecuritycurrency);
    List<TaTraceIndicatorData> taTraceIndicatorData = new ArrayList<>();
    switch (taIndicator) {
    case SMA:
    case EMA:
      ShortMediumLongInputPeriod shortMediumLongInputPeriod = jacksonObjectMapper.readValue(dynamicModel,
          ShortMediumLongInputPeriod.class);
      taTraceIndicatorData = historyquoteJpaRepository.getTaWithShortMediumLongInputPeriod(idSecuritycurrency,
          taIndicator, shortMediumLongInputPeriod, includeDividends);
      break;
    case RSI:
      ShortMediumInputPeriod shortMediumInputPeriod = jacksonObjectMapper.readValue(dynamicModel,
          ShortMediumInputPeriod.class);
      taTraceIndicatorData = historyquoteJpaRepository.getTaWithShortMediumInputPeriod(idSecuritycurrency, taIndicator,
          shortMediumInputPeriod, includeDividends);
      break;
    case BOLLINGER:
      taTraceIndicatorData = historyquoteJpaRepository.getBollingerBands(idSecuritycurrency,
          readValidTaModel(dynamicModel, BollingerInput.class), includeDividends);
      break;
    case MACD:
      taTraceIndicatorData = historyquoteJpaRepository.getMacd(idSecuritycurrency,
          readValidTaModel(dynamicModel, MacdInputPeriod.class), includeDividends);
      break;
    }
    return new ResponseEntity<>(taTraceIndicatorData, HttpStatus.OK);
  }

  /**
   * Reads the parameters of an indicator. The body is a plain text because its structure depends on the indicator, so
   * the constraints of the model are checked here instead of by {@code @Valid}.
   *
   * @param dynamicModel the request body as JSON
   * @param modelClass   the input model of the indicator
   * @return the input model with all constraints fulfilled
   */
  private <T> T readValidTaModel(String dynamicModel, Class<T> modelClass) {
    T model = jacksonObjectMapper.readValue(dynamicModel, modelClass);
    Set<ConstraintViolation<T>> violations = validator.validate(model);
    if (!violations.isEmpty()) {
      throw new ConstraintViolationException(violations);
    }
    return model;
  }

  @Operation(summary = "Returns the supported separators for numbers and the date formats", description = "May be used to show this selection in the UI", tags = {
      Historyquote.TABNAME })
  @GetMapping(value = "/supportedcsvformat", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SupportedCSVFormats> getPossibleCSVFormats() {
    return new ResponseEntity<>(new SupportedCSVFormats(), HttpStatus.OK);
  }

  @Operation(summary = "Import delimited data to EOD", description = "", tags = { Historyquote.TABNAME })
  @PostMapping(value = "/{idSecuritycurrency}/uploadhistoryquotes", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<UploadHistoryquotesSuccess> uploadPdfTransactions(@PathVariable() Integer idSecuritycurrency,
      @RequestParam("file") MultipartFile[] uploadFiles, @RequestParam(required = false) char decimalSeparator,
      @RequestParam(required = false) char thousandSeparator, @RequestParam(required = false) String dateFormat)
      throws Exception {

    HistoryquoteImport historyquoteImport = new HistoryquoteImport(historyquoteJpaRepository, validator,
        dailyLimitService);
    return new ResponseEntity<>(historyquoteImport.uploadHistoryquotes(idSecuritycurrency, uploadFiles,
        new SupportedCSVFormat(decimalSeparator, thousandSeparator, dateFormat)), HttpStatus.OK);
  }

  @Operation(summary = "Delete linear filled and/or manual imported quotes of a period", description = """
      The deletion is limited to the period chosen by the user, so a part of a linear filling can be withdrawn
      without losing the prices before it.""", tags = { Historyquote.TABNAME })
  @DeleteMapping(value = "/delete/{idSecuritycurrency}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<DeleteHistoryquotesSuccess> deleteHistoryquotesByCreateTypes(
      @Parameter(description = "Id of security or currency pair", required = true) @PathVariable Integer idSecuritycurrency,
      @Parameter(description = "Possible values 2 (MANUAL_IMPORTED) or 3 (FILLED_CLOSED_LINEAR_TRADING_DAY)", required = true) @RequestParam(value = "createTypes") List<Byte> historyquoteCreateTypesAsBytes,
      @Parameter(description = "First date of the deleted period, inclusive", required = true) @RequestParam @DateTimeFormat(iso = ISO.DATE) final LocalDate dateFrom,
      @Parameter(description = "Last date of the deleted period, inclusive", required = true) @RequestParam @DateTimeFormat(iso = ISO.DATE) final LocalDate dateTo) {
    return new ResponseEntity<>(historyquoteJpaRepository.deleteHistoryquotesByCreateTypes(idSecuritycurrency,
        historyquoteCreateTypesAsBytes, dateFrom, dateTo), HttpStatus.OK);
  }

  @Operation(summary = "Returns the period the deletion of linear filled and manual imported quotes offers", description = """
      Oldest and most recent stored price of the instrument. Taken from the stored prices themselves, because a linear
      filling may reach beyond the last completed trading day the data quality figures stop at.""", tags = {
      Historyquote.TABNAME })
  @GetMapping(value = "/deletebounds/{idSecuritycurrency}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<HistoryquoteDeleteBounds> getDeleteBounds(
      @Parameter(description = "Id of security or currency pair", required = true) @PathVariable Integer idSecuritycurrency) {
    return new ResponseEntity<>(historyquoteJpaRepository.getDeleteBounds(idSecuritycurrency), HttpStatus.OK);
  }

  @Operation(summary = "Delete single history quote", description = "", tags = { Historyquote.TABNAME })
  @DeleteMapping(value = "/{idHistoryquote}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Void> deleteHistoryquote(@PathVariable final Integer idHistoryquote) {
    Optional<Historyquote> deletedHistoryquoteOpt = deleteById(idHistoryquote);
    historyquoteJpaRepository.afterDelete(deletedHistoryquoteOpt);
    return ResponseEntity.ok().build();
  }

  @Override
  protected Auditable getParentSecurityCurrency(User user, Integer idSecuritycurrency) {
    return historyquoteJpaRepository.getParentSecurityCurrency(user, idSecuritycurrency);
  }

  @Override
  protected boolean isImmutableCreateType(Historyquote entity) {
    return entity.getCreateType() == HistoryquoteCreateType.CALCULATED;
  }

  @Override
  protected UpdateCreateJpaRepository<Historyquote> getUpdateCreateJpaRepository() {
    return historyquoteJpaRepository;
  }

}
