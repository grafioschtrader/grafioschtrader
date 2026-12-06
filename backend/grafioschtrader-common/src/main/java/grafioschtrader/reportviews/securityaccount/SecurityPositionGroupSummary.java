package grafioschtrader.reportviews.securityaccount;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.common.DataHelper;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.types.AlgoRecommendationAction;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Base class for aggregating security positions into logical groups by classification criteria")
public abstract class SecurityPositionGroupSummary {

  /**
   * Target share of total net equity of the whole group in percentage points. Only the rebalancing comparison fills
   * these; every other grouping leaves them null, and its report then simply has no such columns.
   */
  @Schema(description = "Target share of total net equity of the group in percentage points")
  public Double groupTargetPercentage;
  public Double groupParentDeviation;
  public Double groupSecurityDeviationPercentage;

  @Schema(description = """
      Lower limit of the allocation range of the group as a share of net equity. For the cash group it is 100 minus the
      upper limit of the AlgoTop.""")
  public Double groupLowerPercentage;

  @Schema(description = """
      Upper limit of the allocation range of the group as a share of net equity. For the cash group it is 100 minus the
      lower limit of the AlgoTop.""")
  public Double groupUpperPercentage;

  @Schema(description = "The group lies outside its allocation range")
  public boolean groupOutsideRange;
  public Integer groupMaxTradedSecuritiesPerAssetclass;
  public Double groupRequestedAdjustment;
  public Double groupResidual;

  @Schema(description = "Actual share of total net equity of the group in percentage points")
  public Double groupActualPercentage;

  @Schema(description = "Actual minus target of the group, in percentage points")
  public Double groupDeviationPercentage;

  @Schema(description = "Direction of the proposed trade for the group as a whole")
  public AlgoRecommendationAction groupRecommendedAction;

  @Schema(description = "Size of the proposed trade for the group in main currency")
  public Double groupRecommendedAmount;

  @Schema(description = "Locale independent reason token explaining the group recommendation")
  public String groupRecommendationReason;

  @Schema(description = "Total current market value of all securities in the group in main currency")
  public double groupAccountValueSecurityMC;

  @Schema(description = """
      Share of the group in the report total, in percentage points: groupAccountValueSecurityMC divided by
      grandAccountValueSecurityMC. Null when the report total is not positive.""")
  public Double groupShareOfTotalPercentage;

  @Schema(description = "Total gains/losses for all securities in the group in main currency")
  public double groupGainLossSecurityMC = 0.0;

  @Schema(description = "Realized part of groupGainLossSecurityMC, at the exchange rate of the report")
  public double groupRealizedGainLossSecurityMC = 0.0;
  @Schema(description = "Income part of groupGainLossSecurityMC: dividends and accrued interest")
  public double groupIncomeGainLossSecurityMC = 0.0;
  @Schema(description = "Unrealized part of groupGainLossSecurityMC")
  public double groupUnrealizedGainLossSecurityMC = 0.0;

  @Schema(description = "Total currency exchange gains/losses for the group in main currency")
  public double groupGainLossCurrencyMC = 0.0;

  @Schema(description = "Total value of short positions in the group adjusted for leverage")
  public double groupValueSecurityShort;

  @Schema(description = "Total risk exposure for all securities in the group in main currency")
  public double groupSecurityRiskMC;

  @Schema(description = "Total excluded dividend tax for all securities in the group in main currency")
  public double groupExcludedDivTaxMC;

  @Schema(description = """
      Sum of the known disposal costs of the estimated positions of the group in main currency. Null when no position
      of the group was estimated.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public Double groupDisposalCostMC;

  @Schema(description = "False when the disposal costs of at least one position of the group are incomplete")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public Boolean groupDisposalComplete;

  @Schema(description = "List of individual security position summaries within this group")
  public List<SecurityPositionSummary> securityPositionSummaryList = new ArrayList<>();

  /**
   * Decimal precision for monetary values in the original security currency. Used by getter methods to provide
   * appropriately rounded values for display while maintaining calculation accuracy in the underlying aggregation
   * fields.
   */
  protected int precision;

  /**
   * Decimal precision for monetary values converted to the main currency. Ensures proper rounding for main currency
   * conversions, which may have different precision requirements than the original security currencies.
   */
  private int precisionMC;

  public SecurityPositionGroupSummary(int precision) {
    this.precision = precision;
  }

  /**
   * Adds a security position to this group and aggregates its financial metrics into the group totals. This method
   * performs the core aggregation logic, updating all relevant group-level financial metrics with the values from the
   * individual position.
   *
   * <p>
   * Leverage factor considerations are critical for accurate risk assessment, particularly for derivative instruments,
   * margin trading, and leveraged ETFs where the actual risk exposure may be significantly different from the nominal
   * position value.
   * </p>
   *
   * @param securityPositionSummary the individual security position to add to this group
   */
  public void addToGroupSummaryAndCalcGroupTotals(SecurityPositionSummary securityPositionSummary) {
    precision = securityPositionSummary.precision;
    precisionMC = securityPositionSummary.precisionMC;
    securityPositionSummaryList.add(securityPositionSummary);
    groupGainLossSecurityMC += securityPositionSummary.gainLossSecurityMC;
    groupRealizedGainLossSecurityMC += securityPositionSummary.realizedGainLossSecurityMC();
    groupIncomeGainLossSecurityMC += securityPositionSummary.incomeGainLossSecurityMC;
    groupUnrealizedGainLossSecurityMC += securityPositionSummary.unrealizedGainLossSecurityMC;
    groupGainLossCurrencyMC += securityPositionSummary.gainLossCurrencyMC;
    groupAccountValueSecurityMC += securityPositionSummary.accountValueSecurityMC;

    groupValueSecurityShort += securityPositionSummary.valueSecurity
        * securityPositionSummary.securitycurrency.getLeverageFactor();
    securityPositionSummary.securityRiskMC = securityPositionSummary.valueSecurityMC
        * securityPositionSummary.securitycurrency.getLeverageFactor();

    groupSecurityRiskMC += securityPositionSummary.securityRiskMC;
    groupExcludedDivTaxMC += securityPositionSummary.excludedDivTaxMC;
    if (securityPositionSummary.disposalComplete != null && securityPositionSummary.disposalCostMC != null) {
      groupDisposalCostMC = (groupDisposalCostMC == null ? 0.0 : groupDisposalCostMC)
          + securityPositionSummary.disposalCostMC;
      groupDisposalComplete = (groupDisposalComplete == null || groupDisposalComplete)
          && securityPositionSummary.disposalComplete;
    }
  }

  /** Match the percentage precision of individual report positions without rounding the aggregation fields. */
  public Double getGroupTargetPercentage() {
    return groupTargetPercentage == null ? null : DataBusinessHelper.roundPercentage(groupTargetPercentage);
  }

  public Double getGroupActualPercentage() {
    return groupActualPercentage == null ? null : DataBusinessHelper.roundPercentage(groupActualPercentage);
  }

  public Double getGroupDeviationPercentage() {
    return groupDeviationPercentage == null ? null : DataBusinessHelper.roundPercentage(groupDeviationPercentage);
  }

  public Double getGroupParentDeviation() {
    return groupParentDeviation == null ? null : DataBusinessHelper.roundPercentage(groupParentDeviation);
  }

  public Double getGroupLowerPercentage() {
    return groupLowerPercentage == null ? null : DataBusinessHelper.roundPercentage(groupLowerPercentage);
  }

  public Double getGroupUpperPercentage() {
    return groupUpperPercentage == null ? null : DataBusinessHelper.roundPercentage(groupUpperPercentage);
  }

  public boolean isGroupOutsideRange() {
    return groupOutsideRange;
  }

  public Double getGroupSecurityDeviationPercentage() {
    return groupSecurityDeviationPercentage == null ? null
        : DataBusinessHelper.roundPercentage(groupSecurityDeviationPercentage);
  }

  public Double getGroupShareOfTotalPercentage() {
    return groupShareOfTotalPercentage == null ? null : DataBusinessHelper.roundPercentage(groupShareOfTotalPercentage);
  }

  public double getGroupAccountValueSecurityMC() {
    return DataHelper.round(groupAccountValueSecurityMC, precisionMC);
  }

  public double getGroupGainLossSecurityMC() {
    return DataHelper.round(groupGainLossSecurityMC, precisionMC);
  }

  public double getGroupRealizedGainLossSecurityMC() {
    return DataHelper.round(groupRealizedGainLossSecurityMC, precisionMC);
  }

  public double getGroupIncomeGainLossSecurityMC() {
    return DataHelper.round(groupIncomeGainLossSecurityMC, precisionMC);
  }

  public double getGroupUnrealizedGainLossSecurityMC() {
    return DataHelper.round(groupUnrealizedGainLossSecurityMC, precisionMC);
  }

  public double getGroupValueSecurityShort() {
    return DataHelper.round(groupValueSecurityShort, precision);
  }

  public double getGroupSecurityRiskMC() {
    return DataHelper.round(groupSecurityRiskMC, precisionMC);
  }

  public double getGroupGainLossCurrencyMC() {
    return DataHelper.round(groupGainLossCurrencyMC, precisionMC);
  }

  public double getGroupExcludedDivTaxMC() {
    return DataHelper.round(groupExcludedDivTaxMC, precisionMC);
  }

  public Double getGroupDisposalCostMC() {
    return groupDisposalCostMC == null ? null : DataHelper.round(groupDisposalCostMC, precisionMC);
  }

  @Schema(description = "Account value of the group in main currency less its known disposal costs")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public Double getGroupValueAfterDisposalMC() {
    return groupDisposalCostMC == null ? null
        : DataHelper.round(groupAccountValueSecurityMC - groupDisposalCostMC, precisionMC);
  }

}
