package grafioschtrader.entities;

import java.time.LocalDate;
import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafiosch.entities.AdminEntity;
import grafiosch.entities.BaseID;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One replay request in the simulation run log: its start profile, known before the first replay day, and its measured
 * outcome. The row is anonymous - no tenant, user, strategy or instrument reference - so it outlives the simulation
 * environment and the account it came from, and it belongs to no data export. Only the replay writes it; an
 * administrator reads it. A null value means the figure is not known for the outcome of the request, never zero.
 */
@Schema(description = """
    One replay request of the simulation run log with its start profile and its measured outcome, without any reference
    to a tenant, user, strategy or instrument. A null value means the figure is not known for this outcome.""")
@Entity
@Table(name = AlgoSimulationRunLog.TABNAME)
public class AlgoSimulationRunLog extends BaseID<Integer> implements AdminEntity {

  public static final String TABNAME = "algo_simulation_run_log";

  @Schema(description = "Identifier of the row")
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_run_log")
  private Integer idRunLog;


  @Schema(description = "Time the row was written, in UTC")
  @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND)
  @Column(name = "finished_at")
  private LocalDateTime finishedAt;

  @Schema(description = """
      How the request ended: COMPLETED, CANCELLED, RUN_FAILED, REJECTED_LIMIT (day limit) or REJECTED_BUSY (replay pool full)""")
  @Column(name = "outcome")
  private String outcome;

  @Schema(description = "Opening date of the environment")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "opening_date")
  private LocalDate openingDate;

  @Schema(description = "Requested end date")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "end_date")
  private LocalDate endDate;

  @Schema(description = "Trading days of the requested horizon, the figure the day limit is compared with")
  @Column(name = "trading_days_planned")
  private Integer tradingDaysPlanned;

  @Schema(description = """
      Distinct strategy implementation type values of the hierarchy, ascending and comma separated; null without any strategy""")
  @Column(name = "strategy_impls")
  private String strategyImpls;

  @Schema(description = "Instruments of the input snapshot")
  @Column(name = "instruments")
  private Integer instruments;

  @Schema(description = "Distinct currencies of those instruments plus the tenant currency")
  @Column(name = "currencies")
  private Integer currencies;

  @Schema(description = "Security accounts of the environment")
  @Column(name = "security_accounts")
  private Integer securityAccounts;

  @Schema(description = "Cash accounts of the environment")
  @Column(name = "cash_accounts")
  private Integer cashAccounts;

  @Schema(description = "Asset class buckets below the AlgoTop")
  @Column(name = "algo_classes")
  private Integer algoClasses;

  @Schema(description = "Rebalancing checkpoints per year; null without a rebalancing strategy")
  @Column(name = "rebalancing_per_year")
  private Integer rebalancingPerYear;

  @Schema(description = "Cash account standing orders of the input snapshot")
  @Column(name = "cash_standing_orders")
  private Integer cashStandingOrders;

  @Schema(description = "Security standing orders of the input snapshot")
  @Column(name = "security_standing_orders")
  private Integer securityStandingOrders;

  @Schema(description = "Whether the run applied tax models")
  @Column(name = "apply_tax_models")
  private Boolean applyTaxModels;

  @Schema(description = "Whether the run generated bond coupons")
  @Column(name = "generate_bond_coupons")
  private Boolean generateBondCoupons;

  @Schema(description = "Whether custody fees were modelled")
  @Column(name = "custody_modelled")
  private Boolean custodyModelled;

  @Schema(description = "Whether a transaction fee model was active")
  @Column(name = "fee_model_active")
  private Boolean feeModelActive;

  @Schema(description = "Whether the environment opened holding positions rather than cash only")
  @Column(name = "opening_with_positions")
  private Boolean openingWithPositions;

  @Schema(description = "Transactions of the opening ledger the replay started from")
  @Column(name = "opening_transactions")
  private Integer openingTransactions;

  @Schema(description = """
      Active mean reversion pairs of strategy and instrument, each evaluated on every trading day""")
  @Column(name = "mean_reversion_scopes")
  private Integer meanReversionScopes;

  @Schema(description = "Exposure signal series checked on every session")
  @Column(name = "exposure_series_daily")
  private Integer exposureSeriesDaily;

  @Schema(description = "Exposure signal series checked on the last session of the week")
  @Column(name = "exposure_series_weekly")
  private Integer exposureSeriesWeekly;

  @Schema(description = "Exposure signal series checked on the last session of the month")
  @Column(name = "exposure_series_monthly")
  private Integer exposureSeriesMonthly;

  @Schema(description = "Duration of the request-side preparation in milliseconds")
  @Column(name = "ms_prepare")
  private Integer msPrepare;

  @Schema(description = "Time the run occupied a replay worker in milliseconds; null for a refused request")
  @Column(name = "duration_ms")
  private Long durationMs;

  @Schema(description = "Worker time until the first timeline date: reset, opening valuation, state and schedules")
  @Column(name = "ms_init")
  private Integer msInit;

  @Schema(description = "Valuations outside the other steps, i.e. those of the liquidation phase")
  @Column(name = "ms_valuation")
  private Integer msValuation;

  @Schema(description = "Initial purchase, checkpoints and their follow-up days")
  @Column(name = "ms_rebalancing")
  private Integer msRebalancing;

  @Schema(description = "Evaluation and execution of the exposure signals")
  @Column(name = "ms_exposure")
  private Integer msExposure;

  @Schema(description = "Evaluation and fills of the mean reversion strategies")
  @Column(name = "ms_mean_reversion")
  private Integer msMeanReversion;

  @Schema(description = "Dividends, terminal events, custody fees, standing orders and overdraft interest")
  @Column(name = "ms_income")
  private Integer msIncome;

  @Schema(description = "Valuation series, metrics and the final result row")
  @Column(name = "ms_finish")
  private Integer msFinish;

  @Schema(description = "Step running when the run failed; null for completed and cancelled runs")
  @Column(name = "failed_step")
  private String failedStep;

  @Schema(description = "Trading days the run evaluated")
  @Column(name = "trading_days_done")
  private Integer tradingDaysDone;

  @Schema(description = "Dates of the timeline processed, including non-trading days with bookings")
  @Column(name = "timeline_dates")
  private Integer timelineDates;

  @Schema(description = "Instruments of the run at its end, including those a proposal added")
  @Column(name = "securities_end")
  private Integer securitiesEnd;

  @Schema(description = "Rebalancing plans evaluated: initial purchase, checkpoints and follow-up days")
  @Column(name = "checkpoints")
  private Integer checkpoints;

  @Schema(description = "Sample dates the exposure signals decided on, across all series")
  @Column(name = "exposure_checks")
  private Integer exposureChecks;

  @Schema(description = "Rows written to the audit trail")
  @Column(name = "events_written")
  private Integer eventsWritten;

  @Schema(description = "Transactions booked by the run, funding transfers included")
  @Column(name = "transactions_booked")
  private Integer transactionsBooked;

  @Schema(description = "Processors available to the server")
  @Column(name = "processors")
  private Integer processors;

  @Schema(description = "Whether another replay worker executed at any time during this run")
  @Column(name = "overlapped")
  private Boolean overlapped;

  @Schema(description = "Version of the server that executed the run")
  @Column(name = "gt_version")
  private String gtVersion;

  @Override
  public Integer getId() {
    return idRunLog;
  }

  public Integer getIdRunLog() {
    return idRunLog;
  }

  public LocalDateTime getFinishedAt() {
    return finishedAt;
  }

  public void setFinishedAt(LocalDateTime finishedAt) {
    this.finishedAt = finishedAt;
  }

  public String getOutcome() {
    return outcome;
  }

  public void setOutcome(String outcome) {
    this.outcome = outcome;
  }

  public LocalDate getOpeningDate() {
    return openingDate;
  }

  public void setOpeningDate(LocalDate openingDate) {
    this.openingDate = openingDate;
  }

  public LocalDate getEndDate() {
    return endDate;
  }

  public void setEndDate(LocalDate endDate) {
    this.endDate = endDate;
  }

  public Integer getTradingDaysPlanned() {
    return tradingDaysPlanned;
  }

  public void setTradingDaysPlanned(Integer tradingDaysPlanned) {
    this.tradingDaysPlanned = tradingDaysPlanned;
  }

  public String getStrategyImpls() {
    return strategyImpls;
  }

  public void setStrategyImpls(String strategyImpls) {
    this.strategyImpls = strategyImpls;
  }

  public Integer getInstruments() {
    return instruments;
  }

  public void setInstruments(Integer instruments) {
    this.instruments = instruments;
  }

  public Integer getCurrencies() {
    return currencies;
  }

  public void setCurrencies(Integer currencies) {
    this.currencies = currencies;
  }

  public Integer getSecurityAccounts() {
    return securityAccounts;
  }

  public void setSecurityAccounts(Integer securityAccounts) {
    this.securityAccounts = securityAccounts;
  }

  public Integer getCashAccounts() {
    return cashAccounts;
  }

  public void setCashAccounts(Integer cashAccounts) {
    this.cashAccounts = cashAccounts;
  }

  public Integer getAlgoClasses() {
    return algoClasses;
  }

  public void setAlgoClasses(Integer algoClasses) {
    this.algoClasses = algoClasses;
  }

  public Integer getRebalancingPerYear() {
    return rebalancingPerYear;
  }

  public void setRebalancingPerYear(Integer rebalancingPerYear) {
    this.rebalancingPerYear = rebalancingPerYear;
  }

  public Integer getCashStandingOrders() {
    return cashStandingOrders;
  }

  public void setCashStandingOrders(Integer cashStandingOrders) {
    this.cashStandingOrders = cashStandingOrders;
  }

  public Integer getSecurityStandingOrders() {
    return securityStandingOrders;
  }

  public void setSecurityStandingOrders(Integer securityStandingOrders) {
    this.securityStandingOrders = securityStandingOrders;
  }

  public Boolean getApplyTaxModels() {
    return applyTaxModels;
  }

  public void setApplyTaxModels(Boolean applyTaxModels) {
    this.applyTaxModels = applyTaxModels;
  }

  public Boolean getGenerateBondCoupons() {
    return generateBondCoupons;
  }

  public void setGenerateBondCoupons(Boolean generateBondCoupons) {
    this.generateBondCoupons = generateBondCoupons;
  }

  public Boolean getCustodyModelled() {
    return custodyModelled;
  }

  public void setCustodyModelled(Boolean custodyModelled) {
    this.custodyModelled = custodyModelled;
  }

  public Boolean getFeeModelActive() {
    return feeModelActive;
  }

  public void setFeeModelActive(Boolean feeModelActive) {
    this.feeModelActive = feeModelActive;
  }

  public Boolean getOpeningWithPositions() {
    return openingWithPositions;
  }

  public void setOpeningWithPositions(Boolean openingWithPositions) {
    this.openingWithPositions = openingWithPositions;
  }

  public Integer getOpeningTransactions() {
    return openingTransactions;
  }

  public void setOpeningTransactions(Integer openingTransactions) {
    this.openingTransactions = openingTransactions;
  }

  public Integer getMeanReversionScopes() {
    return meanReversionScopes;
  }

  public void setMeanReversionScopes(Integer meanReversionScopes) {
    this.meanReversionScopes = meanReversionScopes;
  }

  public Integer getExposureSeriesDaily() {
    return exposureSeriesDaily;
  }

  public void setExposureSeriesDaily(Integer exposureSeriesDaily) {
    this.exposureSeriesDaily = exposureSeriesDaily;
  }

  public Integer getExposureSeriesWeekly() {
    return exposureSeriesWeekly;
  }

  public void setExposureSeriesWeekly(Integer exposureSeriesWeekly) {
    this.exposureSeriesWeekly = exposureSeriesWeekly;
  }

  public Integer getExposureSeriesMonthly() {
    return exposureSeriesMonthly;
  }

  public void setExposureSeriesMonthly(Integer exposureSeriesMonthly) {
    this.exposureSeriesMonthly = exposureSeriesMonthly;
  }

  public Integer getMsPrepare() {
    return msPrepare;
  }

  public void setMsPrepare(Integer msPrepare) {
    this.msPrepare = msPrepare;
  }

  public Long getDurationMs() {
    return durationMs;
  }

  public void setDurationMs(Long durationMs) {
    this.durationMs = durationMs;
  }

  public Integer getMsInit() {
    return msInit;
  }

  public void setMsInit(Integer msInit) {
    this.msInit = msInit;
  }

  public Integer getMsValuation() {
    return msValuation;
  }

  public void setMsValuation(Integer msValuation) {
    this.msValuation = msValuation;
  }

  public Integer getMsRebalancing() {
    return msRebalancing;
  }

  public void setMsRebalancing(Integer msRebalancing) {
    this.msRebalancing = msRebalancing;
  }

  public Integer getMsExposure() {
    return msExposure;
  }

  public void setMsExposure(Integer msExposure) {
    this.msExposure = msExposure;
  }

  public Integer getMsMeanReversion() {
    return msMeanReversion;
  }

  public void setMsMeanReversion(Integer msMeanReversion) {
    this.msMeanReversion = msMeanReversion;
  }

  public Integer getMsIncome() {
    return msIncome;
  }

  public void setMsIncome(Integer msIncome) {
    this.msIncome = msIncome;
  }

  public Integer getMsFinish() {
    return msFinish;
  }

  public void setMsFinish(Integer msFinish) {
    this.msFinish = msFinish;
  }

  public String getFailedStep() {
    return failedStep;
  }

  public void setFailedStep(String failedStep) {
    this.failedStep = failedStep;
  }

  public Integer getTradingDaysDone() {
    return tradingDaysDone;
  }

  public void setTradingDaysDone(Integer tradingDaysDone) {
    this.tradingDaysDone = tradingDaysDone;
  }

  public Integer getTimelineDates() {
    return timelineDates;
  }

  public void setTimelineDates(Integer timelineDates) {
    this.timelineDates = timelineDates;
  }

  public Integer getSecuritiesEnd() {
    return securitiesEnd;
  }

  public void setSecuritiesEnd(Integer securitiesEnd) {
    this.securitiesEnd = securitiesEnd;
  }

  public Integer getCheckpoints() {
    return checkpoints;
  }

  public void setCheckpoints(Integer checkpoints) {
    this.checkpoints = checkpoints;
  }

  public Integer getExposureChecks() {
    return exposureChecks;
  }

  public void setExposureChecks(Integer exposureChecks) {
    this.exposureChecks = exposureChecks;
  }

  public Integer getEventsWritten() {
    return eventsWritten;
  }

  public void setEventsWritten(Integer eventsWritten) {
    this.eventsWritten = eventsWritten;
  }

  public Integer getTransactionsBooked() {
    return transactionsBooked;
  }

  public void setTransactionsBooked(Integer transactionsBooked) {
    this.transactionsBooked = transactionsBooked;
  }

  public Integer getProcessors() {
    return processors;
  }

  public void setProcessors(Integer processors) {
    this.processors = processors;
  }

  public Boolean getOverlapped() {
    return overlapped;
  }

  public void setOverlapped(Boolean overlapped) {
    this.overlapped = overlapped;
  }

  public String getGtVersion() {
    return gtVersion;
  }

  public void setGtVersion(String gtVersion) {
    this.gtVersion = gtVersion;
  }
}
