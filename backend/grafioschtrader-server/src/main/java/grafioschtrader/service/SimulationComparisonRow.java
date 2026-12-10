package grafioschtrader.service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafioschtrader.GlobalConstants;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.entities.AlgoSimulationResult;
import grafioschtrader.entities.Tenant;
import grafioschtrader.types.AlgoSimulationRunStatus;
import grafioschtrader.types.SimulationInitializationMode;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One row of the comparison of simulation environments: the latest historical replay of an environment together with
 * the figures derived from it. Every return, ratio of returns and share is already in percent, unlike the decimal
 * ratios of {@link AlgoSimulationResult}, so that a column filter compares against the value the reader sees. Every
 * figure of the result is empty for a run that did not complete.
 */
@Schema(description = """
    The latest historical replay of one simulation environment with the figures derived from it, as one row of the
    comparison of all environments of the main tenant. Returns, the drawdown and the win rate are in percent already;
    amounts are in the currency of the environment.""")
public record SimulationComparisonRow(
    @Schema(description = "ID of the simulation environment") Integer idTenant,
    @Schema(description = "Name of the simulation environment") String tenantName,
    @Schema(description = "Name of the strategy hierarchy the environment was created from") String algoTopName,
    @Schema(description = "Currency of the environment; every amount of the row is in it") String currency,
    @Schema(description = "How the opening ledger of the environment was established") SimulationInitializationMode initializationMode,
    @Schema(description = "Lifecycle status of the replay") AlgoSimulationRunStatus status,
    @Schema(description = "Opening date of the replay") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate openingDate,
    @Schema(description = "Last day the replay evaluates") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate endDate,
    @Schema(description = "Length of the replayed period in years of 365.25 days") Double years,
    @Schema(description = "Time at which the replay processing started") @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND) LocalDateTime startedAt,
    @Schema(description = "Time at which the replay processing ended") @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND) LocalDateTime finishedAt,
    @Schema(description = "Seconds the server worked on the replay; empty while it runs") Long runSeconds,
    @Schema(description = "Number of trading days the replay has to evaluate") int tradingDaysTotal,
    @Schema(description = "Number of trading days evaluated") int tradingDaysDone,
    @Schema(description = "Equity on the opening date, first point of the equity curve") Double startEquity,
    @Schema(description = "Equity on the end date, last point of the equity curve") Double endEquity,
    @Schema(description = "Opening equity plus all deposits and withdrawals booked until the end date") Double investedCapital,
    @Schema(description = "End equity less the invested capital: what the replay earned") Double gain,
    @Schema(description = "Return over the whole run in percent") Double totalReturn,
    @Schema(description = "Total return scaled to a calendar year, in percent") Double annualizedReturn,
    @Schema(description = "Largest peak to trough decline of the daily equity, as a negative percentage") Double maxDrawdown,
    @Schema(description = "Calendar days of the longest phase below a previous equity high") Integer maxDrawdownDurationDays,
    @Schema(description = "Annualized Sharpe ratio against a risk free rate of zero") Double sharpeRatio,
    @Schema(description = """
        Annualized return divided by the absolute maximum drawdown. Empty when the equity never fell below a previous
        high, because the ratio has no finite value then.""") Double calmarRatio,
    @Schema(description = "Closed round trips the replay produced") Integer totalTrades,
    @Schema(description = "Closed round trips with a positive result") Integer winningTrades,
    @Schema(description = "Closed round trips with a negative result") Integer losingTrades,
    @Schema(description = "Winning round trips as a percentage of the winning and losing ones; empty without either") Double winRate,
    @Schema(description = "Whether the replay applied the tax models") boolean applyTaxModels,
    @Schema(description = "Whether the replay generated bond coupons") boolean generateBondCoupons,
    @Schema(description = "Fallback dividend payment delay in calendar days") Integer dividendPaymentDelayDays,
    @Schema(description = "Space separated message keys of the conventions the figures were calculated under") String conventions,
    @Schema(description = "Gross dividends paid during the run") Double paidDividends,
    @Schema(description = "Unpaid dividend entitlements at the end date") Double dividendReceivables,
    @Schema(description = "Economic FX markup paid") Double fxMarkupPaid,
    @Schema(description = "Accepted currency conversions without a tariff") Integer fxUncoveredConversions,
    @Schema(description = "Why a cancelled or failed run stopped; empty for a completed one") String failureMessage) {

  private static final double DAYS_PER_YEAR = 365.25;

  /**
   * Builds the row of one environment from its latest replay.
   *
   * @param simulation  the simulation environment
   * @param algoTopName the name of its strategy hierarchy, null when the hierarchy no longer exists
   * @param run         the latest replay of the environment
   * @return the row with the derived figures, empty where the run gives no basis for them
   */
  public static SimulationComparisonRow of(Tenant simulation, String algoTopName, AlgoSimulationResult run) {
    List<SimulationRunEquityPoint> curve = AlgoReplayInputs.readEquitySeries(run.getEquitySeriesJson());
    SimulationRunEquityPoint first = curve.isEmpty() ? null : curve.getFirst();
    SimulationRunEquityPoint last = curve.isEmpty() ? null : curve.getLast();
    return new SimulationComparisonRow(simulation.getIdTenant(), simulation.getTenantName(), algoTopName,
        simulation.getCurrency(), simulation.getSimulationInitializationMode(), run.getStatus(), run.getOpeningDate(),
        run.getEndDate(), years(run.getOpeningDate(), run.getEndDate()), run.getStartedAt(), run.getFinishedAt(),
        runSeconds(run.getStartedAt(), run.getFinishedAt()), run.getTradingDaysTotal(), run.getTradingDaysDone(),
        first == null ? null : amount(first.equity()), last == null ? null : amount(last.equity()),
        last == null ? null : amount(last.investedCapital()),
        last == null ? null : amount(last.equity() - last.investedCapital()), percent(run.getTotalReturn()),
        percent(run.getAnnualizedReturn()), percent(run.getMaxDrawdown()), run.getMaxDrawdownDurationDays(),
        run.getSharpeRatio(), calmar(run.getAnnualizedReturn(), run.getMaxDrawdown()), run.getTotalTrades(),
        run.getWinningTrades(), run.getLosingTrades(), winRate(run.getWinningTrades(), run.getLosingTrades()),
        run.isApplyTaxModels(), run.isGenerateBondCoupons(), run.getDividendPaymentDelayDays(), run.getConventions(),
        run.getPaidDividends(), run.getDividendReceivables(), run.getFxMarkupPaid(), run.getFxUncoveredConversions(),
        run.getFailureMessage());
  }

  static Double years(LocalDate openingDate, LocalDate endDate) {
    return openingDate == null || endDate == null ? null
        : DataHelper.round(ChronoUnit.DAYS.between(openingDate, endDate) / DAYS_PER_YEAR, 2);
  }

  private static Long runSeconds(LocalDateTime startedAt, LocalDateTime finishedAt) {
    return startedAt == null || finishedAt == null ? null : Duration.between(startedAt, finishedAt).toSeconds();
  }

  private static Double amount(double value) {
    return DataBusinessHelper.roundStandard(value);
  }

  private static Double percent(Double ratio) {
    return ratio == null ? null : DataHelper.round(ratio * 100, GlobalConstants.FID_PERCENTAGE_FRACTION);
  }

  /**
   * @param annualizedReturn the annualized return as a decimal
   * @param maxDrawdown      the maximum drawdown as a negative decimal
   * @return the Calmar ratio, null when either is unknown or the equity never fell below a previous high
   */
  static Double calmar(Double annualizedReturn, Double maxDrawdown) {
    if (annualizedReturn == null || maxDrawdown == null || maxDrawdown >= 0) {
      return null;
    }
    return DataHelper.round(annualizedReturn / -maxDrawdown, 2);
  }

  /**
   * @return winning round trips in percent of the winning and losing ones, null when there are neither
   */
  static Double winRate(Integer winningTrades, Integer losingTrades) {
    int winning = winningTrades == null ? 0 : winningTrades;
    int decided = winning + (losingTrades == null ? 0 : losingTrades);
    return decided == 0 ? null : DataHelper.round(100.0 * winning / decided, GlobalConstants.FID_PERCENTAGE_FRACTION);
  }
}
