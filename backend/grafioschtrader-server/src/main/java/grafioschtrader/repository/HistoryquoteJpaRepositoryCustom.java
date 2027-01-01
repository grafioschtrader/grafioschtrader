package grafioschtrader.repository;

import java.text.ParseException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;

import grafiosch.entities.Auditable;
import grafiosch.entities.User;
import grafiosch.repository.BaseRepositoryCustom;
import grafioschtrader.dto.DeleteHistoryquotesSuccess;
import grafioschtrader.dto.HistoryquoteChartResponse;
import grafioschtrader.dto.HistoryquoteDeleteBounds;
import grafioschtrader.dto.HistoryquotesWithMissings;
import grafioschtrader.dto.IDateAndClose;
import grafioschtrader.dto.ISecuritycurrencyIdDateClose;
import grafioschtrader.dto.UserAuditable;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.ta.TaIndicators;
import grafioschtrader.ta.TaTraceIndicatorData;
import grafioschtrader.ta.indicator.model.BollingerInput;
import grafioschtrader.ta.indicator.model.MacdInputPeriod;
import grafioschtrader.ta.indicator.model.ShortMediumInputPeriod;
import grafioschtrader.ta.indicator.model.ShortMediumLongInputPeriod;

public interface HistoryquoteJpaRepositoryCustom extends BaseRepositoryCustom<Historyquote> {

  /**
   * Retrieves the closing price (either raw or adjusted) for a specific security on or before a given date string.
   *
   * This is a convenience method that parses the date from a string and delegates to the main method that accepts a
   * Date object.
   *
   * @param idSecuritycurrency the ID of the security or currency pair
   * @param dateString         the target date as a string (formatted according to SHORT_STANDARD_DATE_FORMAT)
   * @param asTraded           if true, returns the close price adjusted for splits (as-traded), otherwise returns the
   *                           raw close
   * @return an object containing the security or currency ID, applicable date, and (optionally adjusted) close price,
   *         or null if no historical quote is found
   * @throws ParseException if the dateString cannot be parsed
   */
  ISecuritycurrencyIdDateClose getCertainOrOlderDayInHistorquoteByIdSecuritycurrency(Integer idSecuritycurrency,
      String dateString, boolean asTraded) throws ParseException;

  /**
   * Retrieves the closing price (either raw or adjusted) for a specific security on or before a given date.
   *
   * If a matching historical quote is found, and the `asTraded` flag is true, the method applies the appropriate split
   * factor to the close price.
   *
   * @param idSecuritycurrency the ID of the security or currency
   * @param date               the target date
   * @param asTraded           if true, returns the close price adjusted for splits (as-traded), otherwise returns the
   *                           raw close
   * @return an object containing the security currency ID, applicable date, and (optionally adjusted) close price, or
   *         null if no historical quote is found
   */
  ISecuritycurrencyIdDateClose getCertainOrOlderDayInHistorquoteByIdSecuritycurrency(final Integer idSecuritycurrency,
      final LocalDate date, final boolean asTraded);

  /**
   * Fills missing historical quotes for non-trading days (weekends and holidays) between two existing quotes.
   * <p>
   * Currency pairs require continuous daily price data for accurate transaction calculations on any calendar day. This
   * method creates placeholder quotes for dates between two existing quotes, copying price data from the day before the
   * gap. Each created quote is marked with {@code HistoryquoteCreateType.FILLED_NON_TRADE_DAY}.
   * </p>
   * <p>
   * <b>Concurrency Safety:</b> This method checks for existing dates before inserting to prevent duplicate key
   * violations when concurrent processes (scheduled EOD updates, user actions) attempt to fill the same gaps.
   * </p>
   *
   * @param dayBeforHoleHistoryquote The historical quote immediately before the gap. Its closing price and other values
   *                                 are copied to fill the missing days. Must not be null and must have a valid
   *                                 idSecuritycurrency.
   * @param dayAfterHoleHistoryquote The historical quote immediately after the gap. Defines the exclusive upper bound
   *                                 for the date range to fill. Must not be null.
   */
  void fillMissingPeriodWithHistoryquotes(Historyquote dayBeforHoleHistoryquote, Historyquote dayAfterHoleHistoryquote);

  Auditable getParentSecurityCurrency(final User user, final Historyquote historyquote);

  Auditable getParentSecurityCurrency(final User user, Integer idSecuritycurrency);

  UserAuditable getUserAndCheckSecurityAccess(Integer idSecuritycurrency);

  List<IDateAndClose> getHistoryquoteDateClose(Integer idSecuritycurrency);

  /**
   * Retrieves historical quote data for chart rendering, automatically selecting between OHLC and simple date/close
   * formats based on data availability.
   * <p>
   * This method first checks whether valid OHLC (Open-High-Low-Close) data exists for the security or currency pair by
   * examining the oldest and youngest historyquote records. If both records have non-null, non-zero open/high/low
   * values, it returns full OHLC data suitable for candlestick and OHLC charts. Otherwise, it returns simple date/close
   * data for line charts.
   * </p>
   * <p>
   * The method ensures user access validation before fetching data.
   * </p>
   *
   * <p>
   * With {@code includeDividends} the prices of a dividend-capable security follow the total return rule of
   * {@code TotalReturnAdjuster}; the response then also carries the adjustment steps and a hint when the security
   * should distribute but no dividend lies within the series.
   * </p>
   *
   * @param idSecuritycurrency The unique identifier of the security or currency pair.
   * @param includeDividends   True to add the reinvested dividends to the prices.
   * @return A HistoryquoteChartResponse containing either OHLC data (when available) or simple date/close data. The
   *         response includes an ohlcAvailable flag to indicate which format was returned.
   */
  HistoryquoteChartResponse getHistoryquoteForChart(Integer idSecuritycurrency, boolean includeDividends);

  /**
   * Calculates and returns technical analysis (TA) indicator data for a given security or currency pair, based on
   * specified short, medium, and/or long calculation periods.
   * <p>
   * The method fetches historical closing prices for the instrument, excluding any quotes that were specifically
   * generated to fill non-trading days (i.e., where createType is 1, corresponding to
   * HistoryquoteCreateType.FILLED_NON_TRADE_DAY).
   * </p>
   * <p>
   * It then computes the selected TA indicator (e.g., Simple Moving Average - SMA, Exponential Moving Average - EMA)
   * for each of the period lengths (short, medium, long) that are provided (not null) in the shortMediumLongInputPeriod
   * object and for which sufficient historical data exists.
   * </p>
   * <p>
   * Each successfully calculated indicator series is returned as a TaTraceIndicatorData object within the resulting
   * list.
   * </p>
   *
   * @param idSecuritycurrency         The unique identifier for the security or currency pair.
   * @param taIndicator                The technical indicator to calculate (e.g., SMA, EMA).
   * @param shortMediumLongInputPeriod An object specifying the short, medium, and long periods for the TA calculation.
   *                                   A calculation is performed for a period only if it's not null and enough
   *                                   historical data is available.
   * @param includeDividends           True to calculate the indicator on the total return closes, so that it matches
   *                                   the line drawn with dividends included.
   * @return A list of TaTraceIndicatorData objects, each representing a trace for a calculated indicator over one of
   *         the specified periods. The list can contain up to three entries, or fewer if some periods are invalid or
   *         lack sufficient data. An empty list is returned if no calculations can be performed.
   */
  List<TaTraceIndicatorData> getTaWithShortMediumLongInputPeriod(Integer idSecuritycurrency, TaIndicators taIndicator,
      ShortMediumLongInputPeriod shortMediumLongInputPeriod, boolean includeDividends);

  /**
   * Calculates and returns technical analysis (TA) indicator data for a given security or currency pair, based on
   * specified short and medium calculation periods.
   * <p>
   * This method is used for oscillator indicators like RSI that typically use fewer calculation periods than overlay
   * indicators (SMA/EMA). The short period is required, while the medium period is optional.
   * </p>
   * <p>
   * The method fetches historical closing prices for the instrument, excluding any quotes that were specifically
   * generated to fill non-trading days (i.e., where createType is 1, corresponding to
   * HistoryquoteCreateType.FILLED_NON_TRADE_DAY).
   * </p>
   *
   * @param idSecuritycurrency     The unique identifier for the security or currency pair.
   * @param taIndicator            The technical indicator to calculate (e.g., RSI).
   * @param shortMediumInputPeriod An object specifying the short (required) and medium (optional) periods for the TA
   *                               calculation. The medium period can be null to calculate only one indicator line.
   * @param includeDividends       True to calculate the indicator on the total return closes.
   * @return A list of TaTraceIndicatorData objects, each representing a trace for a calculated indicator over one of
   *         the specified periods. The list can contain up to two entries, or fewer if the medium period is not
   *         specified or lacks sufficient data. An empty list is returned if no calculations can be performed.
   */
  List<TaTraceIndicatorData> getTaWithShortMediumInputPeriod(Integer idSecuritycurrency, TaIndicators taIndicator,
      ShortMediumInputPeriod shortMediumInputPeriod, boolean includeDividends);

  /**
   * Calculates the Bollinger Bands on the closing prices without filled non-trading days.
   *
   * @param idSecuritycurrency The unique identifier for the security or currency pair.
   * @param bollingerInput     The window and the width of the bands; all values are required.
   * @param includeDividends   True to calculate the indicator on the total return closes.
   * @return The lower band, the upper band and the moving average, or an empty list with too few closing prices.
   */
  List<TaTraceIndicatorData> getBollingerBands(Integer idSecuritycurrency, BollingerInput bollingerInput,
      boolean includeDividends);

  /**
   * Calculates the MACD with its signal line and histogram on the closing prices without filled non-trading days.
   *
   * @param idSecuritycurrency The unique identifier for the security or currency pair.
   * @param macdInputPeriod    The periods of the two moving averages and of the signal line; all values are required.
   * @param includeDividends   True to calculate the indicator on the total return closes.
   * @return The histogram, the MACD line and the signal line. Only the MACD line when the history does not suffice for
   *         the signal line, and an empty list when it does not suffice for the longer moving average.
   */
  List<TaTraceIndicatorData> getMacd(Integer idSecuritycurrency, MacdInputPeriod macdInputPeriod,
      boolean includeDividends);

  <S extends Securitycurrency<S>> HistoryquotesWithMissings<S> getHistoryqoutesByIdSecuritycurrencyWithMissing(
      int idSecuritycurrency, boolean isCurrencypair) throws InterruptedException, ExecutionException;

  void afterDelete(Optional<Historyquote> deletedHistoryquoteOpt);

  /**
   * Deletes the linear filled and/or manually imported history quotes of one instrument inside the given period. Both
   * boundary dates belong to the period. Restricting the deletion to a period allows a part of a linear filling to be
   * withdrawn, for example when a new price level applies from a certain date on.
   *
   * @param idSecuritycurreny              the security or currency pair whose quotes are deleted
   * @param historyquoteCreateTypesAsBytes create types to delete, only 2 (MANUAL_IMPORTED) and 3
   *                                       (FILLED_CLOSED_LINEAR_TRADING_DAY) are accepted
   * @param dateFrom                       first date of the deleted period, inclusive
   * @param dateTo                         last date of the deleted period, inclusive
   * @return the number of deleted quotes per create type
   */
  DeleteHistoryquotesSuccess deleteHistoryquotesByCreateTypes(Integer idSecuritycurreny,
      List<Byte> historyquoteCreateTypesAsBytes, LocalDate dateFrom, LocalDate dateTo);

  /**
   * Returns the oldest and the most recent stored price of an instrument, the period the deletion dialog offers. The
   * figures of the data quality are not usable for this, because they stop at the last completed trading day while a
   * linear filling may have written prices beyond it.
   *
   * @param idSecuritycurreny the security or currency pair whose stored period is asked for
   * @return the oldest and the most recent stored price
   */
  HistoryquoteDeleteBounds getDeleteBounds(Integer idSecuritycurreny);

}
