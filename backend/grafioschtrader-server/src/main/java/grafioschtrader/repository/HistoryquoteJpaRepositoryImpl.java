package grafioschtrader.repository;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.ParseException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.ClassUtils;

import com.ezylang.evalex.EvaluationException;

import grafiosch.BaseConstants;
import grafiosch.common.ClientClock;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.Auditable;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.BaseRepositoryImpl;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.dto.DeleteHistoryquotesSuccess;
import grafioschtrader.dto.HistoryquoteChartResponse;
import grafioschtrader.dto.HistoryquoteDateClose;
import grafioschtrader.dto.HistoryquoteDateOHLC;
import grafioschtrader.dto.HistoryquoteDeleteBounds;
import grafioschtrader.dto.HistoryquotesWithMissings;
import grafioschtrader.dto.IDateAndClose;
import grafioschtrader.dto.IHistoryquoteQuality;
import grafioschtrader.dto.ISecuritycurrencyIdDateClose;
import grafioschtrader.dto.UserAuditable;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.projection.IFormulaInSecurity;
import grafioschtrader.entities.projection.IFormulaSecurityLoad;
import grafioschtrader.priceupdate.ThruCalculationHelper;
import grafioschtrader.reports.TotalReturnAdjuster;
import grafioschtrader.reports.TotalReturnAdjuster.TotalReturnFactors;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.service.IndexPriceRoundingService;
import grafioschtrader.ta.TaIndicators;
import grafioschtrader.ta.TaTraceIndicatorData;
import grafioschtrader.ta.indicator.calc.BollingerBands;
import grafioschtrader.ta.indicator.calc.CalcAccessIndicator;
import grafioschtrader.ta.indicator.calc.ExponentialMovingAverage;
import grafioschtrader.ta.indicator.calc.MovingAverageConvergenceDivergence;
import grafioschtrader.ta.indicator.calc.RelativeStrengthIndex;
import grafioschtrader.ta.indicator.calc.SimpleMovingAverage;
import grafioschtrader.ta.indicator.model.BollingerInput;
import grafioschtrader.ta.indicator.model.MacdInputPeriod;
import grafioschtrader.ta.indicator.model.ShortMediumInputPeriod;
import grafioschtrader.ta.indicator.model.ShortMediumLongInputPeriod;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.TaskTypeExtended;

public class HistoryquoteJpaRepositoryImpl extends BaseRepositoryImpl<Historyquote>
    implements HistoryquoteJpaRepositoryCustom {

  private static final Logger log = LoggerFactory.getLogger(HistoryquoteJpaRepositoryImpl.class);

  private static final String INSERT_IGNORE_SQL = "INSERT IGNORE INTO historyquote "
      + "(id_securitycurrency, date, close, open, high, low, volume, create_type, create_modify_time) "
      + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, NOW())";

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private HistoryquoteLegacyJpaRepository historyquoteLegacyJpaRepository;

  @Autowired
  private GlobalparametersService globalparametersService;

  @Autowired
  private IndexPriceRoundingService indexPriceRoundingService;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private SecurityDerivedLinkJpaRepository securityDerivedLinkJpaRepository;

  @Autowired
  private HistoryquotePeriodJpaRepository historyquotePeriodJpaRepository;

  @Autowired
  private SecuritysplitJpaRepository securitysplitJpaRepository;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private DividendJpaRepository dividendJpaRepository;

  @Override
  public ISecuritycurrencyIdDateClose getCertainOrOlderDayInHistorquoteByIdSecuritycurrency(
      final Integer idSecuritycurrency, final String dateString, final boolean asTraded) throws ParseException {
    final LocalDate date = LocalDate.parse(dateString, java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
    return getCertainOrOlderDayInHistorquoteByIdSecuritycurrency(idSecuritycurrency, date, asTraded);
  }

  @Override
  public ISecuritycurrencyIdDateClose getCertainOrOlderDayInHistorquoteByIdSecuritycurrency(
      final Integer idSecuritycurrency, final LocalDate date, final boolean asTraded) {
    final List<Integer> securitycurrencies = new ArrayList<>();
    securitycurrencies.add(idSecuritycurrency);
    final List<? extends ISecuritycurrencyIdDateClose> securitycurrencyIdDateCloseList = historyquoteJpaRepository
        .getIdDateCloseByIdsAndDate(securitycurrencies, date);
    if (securitycurrencyIdDateCloseList.size() == 1) {
      ISecuritycurrencyIdDateClose securitycurrencyIdDateClose = securitycurrencyIdDateCloseList.getFirst();
      if (asTraded) {
        // A historyquote is stored on the connector's current, split-adjusted basis. Multiplying it by the factor of
        // all splits after that date converts it back to the share basis that was actually traded on that day.
        final double factor = Securitysplit.calcSplitFatorForFromDate(
            securitysplitJpaRepository.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecuritycurrency),
            securitycurrencyIdDateClose.getDate());
        return new ISecuritycurrencyIdDateClose() {
          @Override
          public Integer getIdSecuritycurrency() {
            return securitycurrencyIdDateClose.getIdSecuritycurrency();
          }

          @Override
          public LocalDate getDate() {
            return securitycurrencyIdDateClose.getDate();
          }

          @Override
          public double getClose() {
            return DataBusinessHelper.round(securitycurrencyIdDateClose.getClose() * factor);
          }
        };
      }
      return securitycurrencyIdDateClose;
    }
    return null;
  }

  @Override
  public UserAuditable getUserAndCheckSecurityAccess(Integer idSecuritycurrency) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Auditable autitable = historyquoteJpaRepository.getParentSecurityCurrency(user, idSecuritycurrency);
    if (!UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, autitable)) {
      throw new SecurityException(BaseConstants.LIMIT_SECURITY_BREACH);
    }
    return new UserAuditable(autitable, user);
  }

  @Override
  public Auditable getParentSecurityCurrency(final User user, final Historyquote historyquote) {
    return getParentSecurityCurrency(user, historyquote.getIdSecuritycurrency());
  }

  @Override
  public Auditable getParentSecurityCurrency(final User user, Integer idSecuritycurrency) {
    return securityJpaRepository.findById(idSecuritycurrency).map(security -> (Auditable) security)
        .orElseGet(() -> currencypairJpaRepository.getReferenceById(idSecuritycurrency));
  }

  @Override
  @Transactional
  @Modifying
  public Historyquote saveOnlyAttributes(final Historyquote historyquote, final Historyquote existingEntity,
      final Set<Class<? extends Annotation>> updatePropertyLevelClasses) throws Exception {
    // A quote belongs to its instrument, so writing one requires rights on that instrument. Update and delete are
    // checked against the parent by HistoryquoteResourceBase; without this line create was the one path where the
    // daily budget could be spent on an instrument the user does not own.
    getUserAndCheckSecurityAccess(historyquote.getIdSecuritycurrency());
    long dayDiff = checkDatePastMinus1Day(historyquote);

    final Historyquote historyquoteFillDate = historyquoteJpaRepository
        .findByIdSecuritycurrencyAndDateAndCreateTypeFilled(historyquote.getIdSecuritycurrency(),
            historyquote.getDate());
    if (historyquoteFillDate != null) {
      historyquoteJpaRepository.delete(historyquoteFillDate);
    }

    if (existingEntity != null && !historyquote.getDate().equals(existingEntity.getDate())) {
      throw new SecurityException(BaseConstants.FILED_EDIT_SECURITY_BREACH);
    }
    historyquote.setCreateModifyTime(LocalDateTime.now());
    historyquote.setCreateType(HistoryquoteCreateType.ADD_MODIFIED_USER);
    Historyquote historyquoteSaved = historyquoteJpaRepository.save(historyquote);
    updateHolidaysWeekendHistoryquotes(historyquoteSaved);
    updateCalculationByChangedHistoryquote(historyquoteSaved);
    if (dayDiff > 1) {
      Optional<Security> securityOpt = securityJpaRepository.findById(historyquote.getIdSecuritycurrency());
      if (securityOpt.isEmpty()) {
        taskDataChangeJpaRepository
            .save(new TaskDataChange(TaskTypeExtended.REBUILD_HOLDING_CASHACCOUNT_DEPOSIT_OUT_DATED_CURRENCY_PAIR_PRICE,
                TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), null, null));
      }
    }
    return historyquoteSaved;
  }

  private long checkDatePastMinus1Day(Historyquote historyquote) {
    LocalDate hqDate = historyquote.getDate();
    java.time.DayOfWeek dow = hqDate.getDayOfWeek();
    if (dow == java.time.DayOfWeek.SATURDAY || dow == java.time.DayOfWeek.SUNDAY) {
      throw new IllegalArgumentException("The date must be a working day!");
    }

    LocalDate nowDate = ClientClock.today();
    long days = ChronoUnit.DAYS.between(hqDate, nowDate);
    if (days < 1) {
      throw new IllegalArgumentException("The date must be yesterday or older!");
    }
    return days;
  }

  @Override
  @Transactional
  @Modifying
  public void afterDelete(Optional<Historyquote> deletedHistoryquoteOpt) {
    if (deletedHistoryquoteOpt.isPresent()) {
      List<IFormulaSecurityLoad> dependingSecurities = securityJpaRepository
          .getBySecurityDerivedLinkByIdSecurityLink(deletedHistoryquoteOpt.get().getIdSecuritycurrency());
      for (IFormulaInSecurity security : dependingSecurities) {
        historyquoteJpaRepository.deleteByIdSecuritycurrencyAndDate(security.getIdSecuritycurrency(),
            deletedHistoryquoteOpt.get().getDate());
      }
    }
  }

  /**
   * Update linked history quotes in derived instrument.
   *
   * @param savedHistoryquote
   * @throws com.ezylang.evalex.parser.ParseException
   * @throws EvaluationException
   */
  private void updateCalculationByChangedHistoryquote(Historyquote savedHistoryquote)
      throws EvaluationException, com.ezylang.evalex.parser.ParseException {
    List<IFormulaSecurityLoad> dependingSecurities = securityJpaRepository
        .getBySecurityDerivedLinkByIdSecurityLink(savedHistoryquote.getIdSecuritycurrency());

    for (IFormulaInSecurity security : dependingSecurities) {
      List<Historyquote> historyquotes = ThruCalculationHelper.loadDataAndCreateHistoryquotes(
          securityDerivedLinkJpaRepository, historyquoteJpaRepository, security, savedHistoryquote.getDate(),
          savedHistoryquote.getDate());
      for (Historyquote historyquote : historyquotes) {
        // It should only be one
        Optional<Historyquote> historyquoteOptional = historyquoteJpaRepository
            .findByIdSecuritycurrencyAndDate(historyquote.getIdSecuritycurrency(), historyquote.getDate());

        if (historyquoteOptional.isPresent()) {
          historyquoteOptional.get().updateThis(historyquote);
        } else {
          historyquoteJpaRepository.save(historyquote);
        }
      }
    }
  }

  /**
   * Some no trading days are filled with history quote, especially currencies quotes. Those days must be adjusted when
   * a history quote is edited manually.
   *
   * @param historyquoteBefore
   */
  private void updateHolidaysWeekendHistoryquotes(final Historyquote historyquoteBefore) {
    final int maxFillDays = globalparametersService.getMaxFillDaysCurrency();
    Pageable limit = PageRequest.of(0, maxFillDays);
    List<Historyquote> toSaveHistoryquotes = new ArrayList<>();

    List<Historyquote> historyquotes = historyquoteJpaRepository
        .findByIdSecuritycurrencyAndDateGreaterThanOrderByDateAsc(historyquoteBefore.getIdSecuritycurrency(),
            historyquoteBefore.getDate(), limit);
    for (int i = 0; i < historyquotes.size(); i++) {
      Historyquote historyquote = historyquotes.get(i);
      if (historyquote.getCreateType() != HistoryquoteCreateType.FILLED_NON_TRADE_DAY) {
        break;
      }
      if (ChronoUnit.DAYS.between(historyquoteBefore.getDate(), historyquote.getDate()) == i + 1) {
        historyquote.updateThis(historyquoteBefore);
        toSaveHistoryquotes.add(historyquote);
      }
    }
    historyquoteJpaRepository.saveAll(toSaveHistoryquotes);
  }

  /**
   * Fills missing historical quotes for non-trading days (weekends and holidays) between two existing quotes.
   * <p>
   * Currency pairs require continuous daily price data for accurate transaction calculations on any calendar day. This
   * method creates placeholder quotes for dates between two existing quotes, using the closing price from the day
   * before the gap. Each created quote is marked with {@link HistoryquoteCreateType#FILLED_NON_TRADE_DAY} to
   * distinguish it from actual trading day data.
   * </p>
   * <p>
   * <b>Concurrency Safety:</b> This method employs a two-level strategy to handle race conditions that can occur when
   * multiple concurrent processes (e.g., scheduled EOD updates and user-triggered actions) attempt to fill the same
   * gaps simultaneously:
   * <ol>
   * <li>First, it queries existing dates within the target range to avoid obvious duplicates.</li>
   * <li>Uses {@code JdbcTemplate} directly with {@code INSERT IGNORE} to bypass Hibernate entity management. This
   * avoids the "Record has changed since last read" errors that can occur on some MariaDB configurations when using
   * JPA/Hibernate for inserts during concurrent access.</li>
   * </ol>
   * This ensures all valid records are saved even under concurrent access, while gracefully handling duplicates without
   * causing transaction rollback issues.
   * </p>
   * <p>
   * <b>Performance Note:</b> The method fetches only date values (not full entities) to efficiently filter out existing
   * records. Individual INSERT IGNORE operations via JdbcTemplate are used to ensure compatibility across different
   * MariaDB configurations.
   * </p>
   *
   * @param dayBeforHoleHistoryquote The historical quote immediately before the gap. Its closing price and other values
   *                                 are copied to fill the missing days. Must not be null and must have a valid
   *                                 {@code idSecuritycurrency}.
   * @param dayAfterHoleHistoryquote The historical quote immediately after the gap. Defines the exclusive upper bound
   *                                 for the date range to fill. Must not be null.
   */
  @Override
  public void fillMissingPeriodWithHistoryquotes(final Historyquote dayBeforHoleHistoryquote,
      final Historyquote dayAfterHoleHistoryquote) {
    Integer idSecuritycurrency = dayBeforHoleHistoryquote.getIdSecuritycurrency();
    LocalDate fromDate = dayBeforHoleHistoryquote.getDate();
    LocalDate toDate = dayAfterHoleHistoryquote.getDate();

    // Query existing dates to avoid duplicate inserts during concurrent processing
    Set<LocalDate> existingDates = historyquoteJpaRepository
        .findDatesByIdSecuritycurrencyAndDateBetweenExclusive(idSecuritycurrency, fromDate, toDate);

    LocalDate targetDate = fromDate.plusDays(1);
    List<Historyquote> toCreateHistoryquotes = new ArrayList<>();

    while (targetDate.isBefore(toDate)) {
      // Only create quote if no record exists for this date
      if (!existingDates.contains(targetDate)) {
        final Historyquote historyquote = new Historyquote();
        historyquote.updateThis(dayBeforHoleHistoryquote);
        historyquote.setDate(targetDate);
        historyquote.setCreateType(HistoryquoteCreateType.FILLED_NON_TRADE_DAY);
        historyquote.setIdSecuritycurrency(idSecuritycurrency);
        toCreateHistoryquotes.add(historyquote);
      }
      targetDate = targetDate.plusDays(1);
    }

    if (!toCreateHistoryquotes.isEmpty()) {
      int insertedCount = 0;
      for (Historyquote hq : toCreateHistoryquotes) {
        // Use JdbcTemplate directly to bypass Hibernate entity management which can cause
        // "Record has changed since last read" errors on some MariaDB configurations
        int result = jdbcTemplate.update(INSERT_IGNORE_SQL, hq.getIdSecuritycurrency(), hq.getDate(), hq.getClose(),
            hq.getOpen(), hq.getHigh(), hq.getLow(), hq.getVolume(), hq.getCreateType().getValue());
        insertedCount += result;
      }
      int skippedCount = toCreateHistoryquotes.size() - insertedCount;
      if (skippedCount > 0) {
        log.info("Filled non-trade days for security {}: inserted={}, skipped={} (already existed)", idSecuritycurrency,
            insertedCount, skippedCount);
      }
    }
  }

  @SuppressWarnings("unchecked")
  @Override
  public <S extends Securitycurrency<S>> HistoryquotesWithMissings<S> getHistoryqoutesByIdSecuritycurrencyWithMissing(
      int idSecuritycurrency, boolean isCurrencypair) throws InterruptedException, ExecutionException {

    CompletableFuture<IHistoryquoteQuality> historyquoteQualityCF;
    CompletableFuture<Optional<?>> securityOrCurrencypairCF;
    final CompletableFuture<List<Historyquote>> historyquotesCF = CompletableFuture.supplyAsync(
        () -> historyquoteJpaRepository.findByIdSecuritycurrencyAndCreateTypeFalseOrderByDateDesc(idSecuritycurrency));
    if (isCurrencypair) {
      securityOrCurrencypairCF = CompletableFuture
          .supplyAsync(() -> currencypairJpaRepository.findById(idSecuritycurrency));
      historyquoteQualityCF = CompletableFuture
          .supplyAsync(() -> historyquoteJpaRepository.getMissingsDaysCountByIdCurrency(idSecuritycurrency));

    } else {
      securityOrCurrencypairCF = CompletableFuture
          .supplyAsync(() -> securityJpaRepository.findById(idSecuritycurrency));
      historyquoteQualityCF = CompletableFuture
          .supplyAsync(() -> historyquoteJpaRepository.getMissingsDaysCountByIdSecurity(idSecuritycurrency));
    }
    final S securitycurrency = (S) securityOrCurrencypairCF.get().get();
    final List<Historyquote> historyquotes = historyquotesCF.get();
    if (securitycurrency instanceof Security security) {
      roundIndexPrices(security, historyquotes);
    }
    HistoryquotesWithMissings<S> result = new HistoryquotesWithMissings<>(securitycurrency, historyquoteQualityCF.get(),
        historyquotes);
    Integer legacyCount = historyquoteLegacyJpaRepository.countLegacyForSecurity(idSecuritycurrency);
    result.legacyCount = legacyCount == null ? 0 : legacyCount;
    return result;
  }

  @Override
  public List<IDateAndClose> getHistoryquoteDateClose(Integer idSecuritycurrency) {
    UserAccess userAccess = checkUserAccess(idSecuritycurrency);
    if (userAccess.isCurrency) {
      return historyquoteJpaRepository.getByIdSecuritycurrencyAndCreateTypeNotOrderByDate(idSecuritycurrency,
          HistoryquoteCreateType.FILLED_NON_TRADE_DAY.getValue());
    } else {
      if (userAccess.security.getStockexchange().isNoMarketValue()) {
        return historyquotePeriodJpaRepository.getDateAndCloseByIdSecurity(idSecuritycurrency);
      } else {
        // Missing days are only reported as far as the trading calendar of the exchange reaches, otherwise an unknown
        // exchange holiday would show up as a hole in the series.
        return historyquoteJpaRepository.getClosedAndMissingHistoryquoteByIdSecurity(idSecuritycurrency,
            userAccess.security.getStockexchange().getCalendarKnownUntil());
      }
    }

  }

  @Override
  public HistoryquoteChartResponse getHistoryquoteForChart(Integer idSecuritycurrency, boolean includeDividends) {
    UserAccess userAccess = checkUserAccess(idSecuritycurrency);
    HistoryquoteChartResponse response = loadHistoryquoteForChart(idSecuritycurrency);
    if (includeDividends) {
      applyTotalReturn(userAccess.security, response);
    }
    Integer priceFractionDigits = indexPriceRoundingService.resolvePriceFractionDigits(userAccess.security);
    if (priceFractionDigits != null) {
      indexPriceRoundingService.roundChart(response, priceFractionDigits);
    }
    return response;
  }

  private HistoryquoteChartResponse loadHistoryquoteForChart(Integer idSecuritycurrency) {
    Integer ohlcAvailable = historyquoteJpaRepository.isOhlcAvailable(idSecuritycurrency);
    if (Integer.valueOf(1).equals(ohlcAvailable)) {
      List<HistoryquoteDateOHLC> ohlcList = historyquoteJpaRepository
          .findOhlcByIdSecuritycurrencyOrderByDateAsc(idSecuritycurrency);
      boolean volumeAvailable = ohlcList.stream().anyMatch(ohlc -> ohlc.getVolume() != null && ohlc.getVolume() > 0);
      HistoryquoteChartResponse response = HistoryquoteChartResponse.ofOhlc(ohlcList);
      response.setVolumeAvailable(volumeAvailable);
      return response;
    } else {
      List<HistoryquoteDateClose> dateCloseList = historyquoteJpaRepository
          .findDateCloseByIdSecuritycurrencyAndCreateTypeFalseOrderByDateAsc(idSecuritycurrency);
      return HistoryquoteChartResponse.ofDateClose(dateCloseList);
    }
  }

  /**
   * Adds the reinvested dividends to the chart prices of a dividend-capable security. Open, high, low and close of a
   * day are multiplied by the same factor, the volume is unchanged. The youngest quote bounds the ex-dates taken into
   * account, so the latest adjusted price equals the real one.
   *
   * @param security the charted security, null for a currency pair
   * @param response the chart data, changed in place
   */
  private void applyTotalReturn(final Security security, final HistoryquoteChartResponse response) {
    List<LocalDate> dates = response.isOhlcAvailable()
        ? response.getOhlcList().stream().map(HistoryquoteDateOHLC::getDate).toList()
        : response.getDateCloseList().stream().map(HistoryquoteDateClose::getDate).toList();
    if (security == null || dates.isEmpty()) {
      return;
    }
    TotalReturnAdjuster adjuster = TotalReturnAdjuster.load(dividendJpaRepository, List.of(security), dates.getLast());
    if (!adjuster.isAdjusted(security.getIdSecuritycurrency())) {
      return;
    }
    TotalReturnFactors factors = adjuster.getFactors(security.getIdSecuritycurrency());
    if (response.isOhlcAvailable()) {
      for (HistoryquoteDateOHLC ohlc : response.getOhlcList()) {
        double factor = factors.factorForDate(ohlc.getDate());
        ohlc.setOpen(multiply(ohlc.getOpen(), factor));
        ohlc.setHigh(multiply(ohlc.getHigh(), factor));
        ohlc.setLow(multiply(ohlc.getLow(), factor));
        ohlc.setClose(multiply(ohlc.getClose(), factor));
      }
    } else {
      adjustDateClose(response.getDateCloseList(), factors);
    }
    response.setTotalReturn(true);
    response.setTotalReturnFactors(factors.getCumulativeFactors());
    response.setDividendDataMissing(
        adjuster.isMissingDividends(security.getIdSecuritycurrency(), dates.getFirst(), dates.getLast()));
  }

  private static void adjustDateClose(final List<HistoryquoteDateClose> dateCloseList,
      final TotalReturnFactors factors) {
    dateCloseList.forEach(dc -> dc.setClose(multiply(dc.getClose(), factors.factorForDate(dc.getDate()))));
  }

  private static Double multiply(final Double price, final double factor) {
    return price == null ? null : price * factor;
  }

  /**
   * Delivers the history quotes and the intraday prices of an index level rounded to the precision of its currency.
   * Both were loaded by repository calls of other threads and are therefore detached, so the rounding never reaches the
   * database.
   *
   * @param security      the security the history quotes belong to
   * @param historyquotes the detached history quotes of that security
   */
  private void roundIndexPrices(final Security security, final List<Historyquote> historyquotes) {
    Integer priceFractionDigits = indexPriceRoundingService.resolvePriceFractionDigits(security);
    if (priceFractionDigits != null) {
      security.setPriceFractionDigits(priceFractionDigits);
      indexPriceRoundingService.roundHistoryquotes(historyquotes, priceFractionDigits);
    }
  }

  @Override
  public List<TaTraceIndicatorData> getTaWithShortMediumLongInputPeriod(Integer idSecuritycurrency,
      TaIndicators taIndicator, ShortMediumLongInputPeriod shortMediumLongInputPeriod, boolean includeDividends) {
    List<TaTraceIndicatorData> taTraceIndicatorData = new ArrayList<>();
    List<HistoryquoteDateClose> historyquoteDateClose = loadCloseForTa(idSecuritycurrency, includeDividends);
    Class<? extends CalcAccessIndicator> taClass = null;
    if (taIndicator == TaIndicators.SMA) {
      taClass = SimpleMovingAverage.class;
    } else if (taIndicator == TaIndicators.EMA) {
      taClass = ExponentialMovingAverage.class;
    }

    if (shortMediumLongInputPeriod.taShortPeriod != null
        && historyquoteDateClose.size() > shortMediumLongInputPeriod.taShortPeriod) {
      taTraceIndicatorData
          .add(getTrace(taIndicator, taClass, shortMediumLongInputPeriod.taShortPeriod, historyquoteDateClose));
    }

    if (shortMediumLongInputPeriod.taMediumPeriod != null
        && historyquoteDateClose.size() > shortMediumLongInputPeriod.taMediumPeriod) {
      taTraceIndicatorData
          .add(getTrace(taIndicator, taClass, shortMediumLongInputPeriod.taMediumPeriod, historyquoteDateClose));
    }

    if (shortMediumLongInputPeriod.taLongPeriod != null
        && historyquoteDateClose.size() > shortMediumLongInputPeriod.taLongPeriod) {
      taTraceIndicatorData
          .add(getTrace(taIndicator, taClass, shortMediumLongInputPeriod.taLongPeriod, historyquoteDateClose));
    }
    return taTraceIndicatorData;
  }

  @Override
  public List<TaTraceIndicatorData> getTaWithShortMediumInputPeriod(Integer idSecuritycurrency,
      TaIndicators taIndicator, ShortMediumInputPeriod shortMediumInputPeriod, boolean includeDividends) {
    List<TaTraceIndicatorData> taTraceIndicatorData = new ArrayList<>();
    List<HistoryquoteDateClose> historyquoteDateClose = loadCloseForTa(idSecuritycurrency, includeDividends);
    Class<? extends CalcAccessIndicator> taClass = null;
    if (taIndicator == TaIndicators.RSI) {
      taClass = RelativeStrengthIndex.class;
    }

    if (shortMediumInputPeriod.taShortPeriod != null
        && historyquoteDateClose.size() > shortMediumInputPeriod.taShortPeriod) {
      taTraceIndicatorData
          .add(getTrace(taIndicator, taClass, shortMediumInputPeriod.taShortPeriod, historyquoteDateClose));
    }

    if (shortMediumInputPeriod.taMediumPeriod != null
        && historyquoteDateClose.size() > shortMediumInputPeriod.taMediumPeriod) {
      taTraceIndicatorData
          .add(getTrace(taIndicator, taClass, shortMediumInputPeriod.taMediumPeriod, historyquoteDateClose));
    }

    return taTraceIndicatorData;
  }

  @Override
  public List<TaTraceIndicatorData> getBollingerBands(Integer idSecuritycurrency, BollingerInput bollingerInput,
      boolean includeDividends) {
    BollingerBands bollingerBands = new BollingerBands(bollingerInput.taPeriod, bollingerInput.taStandardDeviations);
    loadCloseForTa(idSecuritycurrency, includeDividends)
        .forEach(historyquote -> bollingerBands.addData(historyquote.getDate(), historyquote.getClose()));
    return bollingerBands.getTraces(
        bollingerInput.taPeriod + ", " + new DecimalFormat("0.###", DecimalFormatSymbols.getInstance(Locale.ROOT))
            .format(bollingerInput.taStandardDeviations));
  }

  @Override
  public List<TaTraceIndicatorData> getMacd(Integer idSecuritycurrency, MacdInputPeriod macdInputPeriod,
      boolean includeDividends) {
    List<HistoryquoteDateClose> historyquoteDateClose = loadCloseForTa(idSecuritycurrency, includeDividends);
    if (historyquoteDateClose.size() <= Math.max(macdInputPeriod.taShortPeriod, macdInputPeriod.taLongPeriod)) {
      return List.of();
    }
    MovingAverageConvergenceDivergence macd = new MovingAverageConvergenceDivergence(macdInputPeriod.taShortPeriod,
        macdInputPeriod.taLongPeriod, macdInputPeriod.taSignalPeriod, historyquoteDateClose.size());
    historyquoteDateClose.forEach(historyquote -> macd.addData(historyquote.getDate(), historyquote.getClose()));
    return macd.getTraces();
  }

  /**
   * The closes a technical indicator is calculated on, adjusted like the chart line when dividends are included.
   *
   * @param idSecuritycurrency the security or currency pair
   * @param includeDividends   true to apply the total return rule
   * @return the closes without filled non-trading days, ordered by date
   */
  private List<HistoryquoteDateClose> loadCloseForTa(Integer idSecuritycurrency, boolean includeDividends) {
    UserAccess userAccess = checkUserAccess(idSecuritycurrency);
    List<HistoryquoteDateClose> historyquoteDateClose = historyquoteJpaRepository
        .findDateCloseByIdSecuritycurrencyAndCreateTypeFalseOrderByDateAsc(idSecuritycurrency);
    if (includeDividends && userAccess.security != null && !historyquoteDateClose.isEmpty()) {
      adjustDateClose(historyquoteDateClose,
          TotalReturnAdjuster
              .load(dividendJpaRepository, List.of(userAccess.security), historyquoteDateClose.getLast().getDate())
              .getFactors(idSecuritycurrency));
    }
    return historyquoteDateClose;
  }

  private TaTraceIndicatorData getTrace(TaIndicators taIndicator, Class<? extends CalcAccessIndicator> taClass,
      int period, List<HistoryquoteDateClose> historyquoteDateClose) {
    Constructor<? extends CalcAccessIndicator> constructor = ClassUtils.getConstructorIfAvailable(taClass, int.class,
        int.class);
    CalcAccessIndicator calcAccessIndicator = BeanUtils.instantiateClass(constructor, period,
        historyquoteDateClose.size());
    historyquoteDateClose
        .forEach(historyquote -> calcAccessIndicator.addData(historyquote.getDate(), historyquote.getClose()));

    return new TaTraceIndicatorData(taIndicator, taIndicator.name(), String.valueOf(period),
        calcAccessIndicator.getTaIndicatorData());
  }

  /**
   * Check if user can get this history quotes
   *
   * @param idSecuritycurrency
   */
  private UserAccess checkUserAccess(Integer idSecuritycurrency) {
    if (currencypairJpaRepository.findById(idSecuritycurrency).isPresent()) {
      return new UserAccess(true);
    } else {

      final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();

      return new UserAccess(false, securityJpaRepository
          .findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency(idSecuritycurrency, user.getIdTenant()));
    }
  }

  @Override
  @Transactional
  @Modifying
  public DeleteHistoryquotesSuccess deleteHistoryquotesByCreateTypes(Integer idSecuritycurrency,
      List<Byte> historyquoteCreateTypesAsBytes, LocalDate dateFrom, LocalDate dateTo) {
    historyquoteJpaRepository.getUserAndCheckSecurityAccess(idSecuritycurrency);
    if (dateFrom.isAfter(dateTo)) {
      throw new DataViolationException("date.from", "gt.date.from.after.to", new Object[] { dateFrom, dateTo });
    }

    DeleteHistoryquotesSuccess dhs = new DeleteHistoryquotesSuccess();
    for (Byte historyquoteCreateTypesAsByte : historyquoteCreateTypesAsBytes) {
      HistoryquoteCreateType hct = HistoryquoteCreateType.getHistoryquoteCreateType(historyquoteCreateTypesAsByte);
      switch (hct) {
      case FILLED_CLOSED_LINEAR_TRADING_DAY:
        dhs.filledLinear = historyquoteJpaRepository.deleteByIdSecuritycurrencyAndCreateTypeAndDateBetween(
            idSecuritycurrency, HistoryquoteCreateType.FILLED_CLOSED_LINEAR_TRADING_DAY.getValue(), dateFrom, dateTo);
        break;
      case MANUAL_IMPORTED:
        dhs.manualImported = historyquoteJpaRepository.deleteByIdSecuritycurrencyAndCreateTypeAndDateBetween(
            idSecuritycurrency, HistoryquoteCreateType.MANUAL_IMPORTED.getValue(), dateFrom, dateTo);
        break;
      default:
        throw new SecurityException(BaseConstants.LIMIT_SECURITY_BREACH);
      }
    }
    return dhs;
  }

  @Override
  public HistoryquoteDeleteBounds getDeleteBounds(Integer idSecuritycurrency) {
    historyquoteJpaRepository.getUserAndCheckSecurityAccess(idSecuritycurrency);
    return historyquoteJpaRepository.getMinMaxDateByIdSecuritycurrencyIds(List.of(idSecuritycurrency)).stream()
        .findFirst().map(minMax -> new HistoryquoteDeleteBounds(minMax.getMinDate(), minMax.getMaxDate()))
        .orElseThrow(() -> new DataViolationException("date.from", "gt.not.single.valid.close", null));
  }

  private static class UserAccess {
    public boolean isCurrency;
    public Security security;

    public UserAccess(boolean isCurrency) {
      this.isCurrency = isCurrency;
    }

    public UserAccess(boolean isCurrency, Security security) {
      this.isCurrency = isCurrency;
      this.security = security;
    }

  }

}
