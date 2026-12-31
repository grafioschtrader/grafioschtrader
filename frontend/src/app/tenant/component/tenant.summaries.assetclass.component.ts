import { Securitycurrency } from '../../entities/securitycurrency';
import { DestroyRef, effect, inject, input, untracked } from '@angular/core';
import { Subscription } from 'rxjs';
import { Portfolio } from '../../entities/portfolio';
import { TreeNavigationStateService } from '../../lib/maintree/service/tree.navigation.state.service';
import { PerformanceReportDialogService } from '../../performanceperiod/service/performance-report-dialog.service';
import { TransactionCallParam } from '../../transaction/component/transaction.call.parm';
import { Component, OnDestroy, OnInit } from '@angular/core';
import type { SecurityPositionGrandSummary } from '../../entities/view/security.position.grand.summary';
import type { SecurityPositionSummary } from '../../entities/view/security.position.summary';
import { TranslateModule } from '@ngx-translate/core';
import { SecurityaccountAssetclassCategortypeGroup } from '../../securityaccount/component/securityaccount.assetclass.categortype.group';
import { SecurityaccountAlgoBucketGroup } from '../../securityaccount/component/securityaccount.algo.bucket.group';
import { ParentChildRegisterService } from '../../shared/service/parent.child.register.service';
import { SecurityaccountBaseTable } from '../../securityaccount/component/securityaccount.base.table';
import { AppSettings } from '../../shared/app.settings';
import { OptionalParameters } from '../../historyquote/service/time.series.quotes.service';
import { SelectItem } from '@openng/optimus-ui/api';
import { AlgoTopService } from '../../algo/service/algo.top.service';
import { AlgoTop } from '../../algo/model/algo.top';
import { HelpIds } from '../../lib/help/help.ids';

import { TableModule } from '@openng/optimus-ui/table';
import { DatePicker } from '@openng/optimus-ui/datepicker';
import { FormsModule } from '@angular/forms';
import { SelectModule } from '@openng/optimus-ui/select';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import { ContextMenuModule } from '@openng/optimus-ui/contextmenu';
import { TransactionSecurityTableComponent } from '../../transaction/component/transaction-security-table.component';
import { TransactionSecurityMarginTreetableComponent } from '../../transaction/component/transaction-security-margin-treetable.component';
import { TransactionCashaccountTableComponent } from '../../transaction/component/transaction-cashaccount-table.component';
import { TransactionSecurityEditComponent } from '../../transaction/component/transaction-security-edit.component';
import { ColumnConfig, ColumnGroupConfig } from '../../lib/datashowbase/column.config';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { FeatureType } from '../../lib/login/model/configuration-with-login';
import { GlobalSessionNames } from '../../lib/global.session.names';
import { BaseSettings } from '../../lib/base.settings';
import { TenantHoldingsChartService } from '../service/tenant.holdings.chart.service';
import type { SecurityPositionDynamicGrandSummary } from '../../entities/view/security.position.dynamic.grand.summary';
import type { SecurityPositionDynamicGroupSummary } from '../../entities/view/security.position.dynamic.group.summary';
import { AngularSvgIconModule } from 'angular-svg-icon';
import { NgxFileDropModule } from 'ngx-file-drop';
import { WATCHLIST_LOGO_CELL_STYLE } from '../../shared/securitycurrency/instrument-logo.model';
import { SectorReportInfoComponent } from '../../securityaccount/component/sector-report-info.component';

/**
 * It groups asset classes of securities and includes balance of cash accounts as an asset class.
 *
 * The report serves the tab of the client and the tab of a single portfolio. The route of the portfolio supplies its id;
 * the report is then limited to the securities and cash accounts of that portfolio and valued in its currency.
 *
 * Selecting one of the rule based trading strategies turns the report of the client into an allocation comparison: the
 * positions are then grouped by the buckets of that strategy, and target share, actual share, deviation and the
 * recommended action are shown per instrument, per bucket and for the book as a whole. Without a selection the report
 * is exactly what it was before, which is why the strategy is a selection on this report rather than a report of its
 * own. A strategy compares the holdings of the whole client, so the portfolio tab does not offer it.
 */
@Component({
  templateUrl: '../../securityaccount/view/securityaccount.table.html',
  styleUrl: '../../securityaccount/view/securityaccount.table.css',
  styles: [WATCHLIST_LOGO_CELL_STYLE],
  imports: [
    SectorReportInfoComponent,
    TranslateModule,
    TableModule,
    DatePicker,
    FormsModule,
    SelectModule,
    TooltipModule,
    ContextMenuModule,
    NgxFileDropModule,
    AngularSvgIconModule,
    TransactionSecurityTableComponent,
    TransactionSecurityMarginTreetableComponent,
    TransactionCashaccountTableComponent,
    TransactionSecurityEditComponent
  ]
})
export class TenantSummariesAssetclassComponent extends SecurityaccountBaseTable implements OnInit, OnDestroy {
  /** Portfolio of the route; absent for the tab of the client. */
  readonly id = input<number | null, unknown>(null, {
    transform: (value: unknown) => (value == null || value === '' ? null : Number(value))
  });

  private parentChildRegisterService: ParentChildRegisterService = inject(ParentChildRegisterService);
  private algoTopService: AlgoTopService = inject(AlgoTopService);
  private treeNavState: TreeNavigationStateService = inject(TreeNavigationStateService);

  private statementReports = inject(PerformanceReportDialogService);
  private reportDestroyRef = inject(DestroyRef);
  private tenantHoldingsChartService = inject(TenantHoldingsChartService);
  private readonly reportGroup = 'assetclasstypewithcash';
  private readSubscription?: Subscription;

  override getMenuShowOptionsParam(selected: Securitycurrency) {
    return [
      ...(super.getMenuShowOptionsParam(selected) || []),
      this.statementReports.menu(
        () => this.untilDate,
        () => this.idPortfolio ?? null,
        this.reportDestroyRef
      )
    ];
  }

  constructor() {
    super();
    this.securityaccountGroupBase = new SecurityaccountAssetclassCategortypeGroup(this.translateService, this);
    this.createColumns();

    // A reused portfolio route changes only its id, which must load the report of the other portfolio.
    effect(() => {
      const id = this.id();
      untracked(() => {
        this.idPortfolio = id ?? undefined;
        this.portfolio =
          id == null
            ? undefined
            : (this.treeNavState.getEntity<Portfolio>(AppSettings.DEPOT_CASH_KEY, id) ?? undefined);
        this.readData();
      });
    });
  }

  ngOnInit() {
    this.translateService.get('SECURITY_ASSETCLASS_WITH_CASH').subscribe((translatedTitle) => {
      this.translatedTitle = translatedTitle;
      this.notifyViewChanged();
    });
    this.parentChildRegisterService.initRegistry();
    if (this.id() == null) {
      this.loadAlgoTopOptions();
      this.preselectAlgoTop();
    }
    this.onComponentClick(null);
  }

  readData(): void {
    this.selectedSecurityPositionSummary = null;
    const idPortfolio = this.idPortfolio;
    const observable =
      idPortfolio != null
        ? this.securityaccountService.getSecurityPositionSummaryPortfolio(
            idPortfolio,
            this.reportGroup,
            this.includeClosedPosition,
            this.untilDate
          )
        : this.selectedIdAlgoTop
          ? this.securityaccountService.getRebalancingSummaryTenant(
              this.selectedIdAlgoTop,
              this.includeClosedPosition,
              this.untilDate
            )
          : this.securityaccountService.getSecurityPositionSummaryTenant(
              this.reportGroup,
              this.includeClosedPosition,
              this.untilDate
            );
    // A newer read replaces a pending one, so a slow answer for the previous portfolio or date cannot overwrite it.
    this.readSubscription?.unsubscribe();
    this.readSubscription = observable.subscribe((data: SecurityPositionGrandSummary) => {
      this.getDataToView(data);
      this.initTableTextTranslation();
      if (this.selectedIdAlgoTop) {
        // The action and the reason are stored as locale independent tokens, so the table needs their translations
        // before it can show or sort them.
        this.createTranslatedValueStore(this.securityPositionAll ?? []);
      }
      this.notifyViewChanged();
    });
  }

  /**
   * Switches between the plain asset class grouping and the comparison against one strategy. Both the grouping and
   * the set of columns change, so the table is rebuilt rather than only refilled.
   *
   * @param event - Selection event of the strategy dropdown
   */
  override handleChangeAlgoTop(event: any): void {
    this.selectedIdAlgoTop = event.value;
    this.securityaccountGroupBase = this.selectedIdAlgoTop
      ? new SecurityaccountAlgoBucketGroup(this.translateService, this)
      : new SecurityaccountAssetclassCategortypeGroup(this.translateService, this);
    this.createColumns();
    this.readData();
  }

  ngOnDestroy(): void {
    this.readSubscription?.unsubscribe();
    super.destroy();
  }

  public override getHelpContextId(): string {
    return HelpIds.HELP_PORTFOLIOS_SECURITY_CASH_ACCOUNT_REPORT;
  }

  /**
   * Marks an instrument outside its own allocation range, which is the whole point of the comparison and would
   * otherwise be one number among many. The server decides it, because an instrument owned by an entry strategy is
   * only outside a limit set explicitly on it.
   */
  public override getCellStyle(
    positionSummary: SecurityPositionSummary,
    field: ColumnConfig
  ): { [key: string]: string } {
    const style = super.getCellStyle(positionSummary, field);
    return (field.field === 'parentDeviation' || field.field === 'actualPercentage') && positionSummary?.outsideRange
      ? { ...style, 'font-weight': 'bold', 'background-color': 'var(--gt-cell-warning-bg)' }
      : style;
  }

  /** The comparison against a strategy adds its columns behind the common ones. */
  protected override addReportColumns(): void {
    if (this.selectedIdAlgoTop) {
      this.addRebalancingColumns();
    } else {
      this.rebalancingSummaryFields = null;
    }
  }

  /** The portfolio tab names its portfolio, which also labels the root of the holdings treemap. */
  protected override getTitleChart(): string | undefined {
    const portfolioName = this.portfolio?.name;
    return this.translatedTitle != null && portfolioName
      ? `${this.translatedTitle}: ${portfolioName}`
      : this.translatedTitle;
  }

  /**
   * This report has a chart component of its own, in which the user selects between the asset class chart and the
   * holdings treemap.
   */
  protected override navigateToChartRoute(): void {
    this.router.navigate([
      BaseSettings.MAINVIEW_KEY + '/',
      { outlets: { mainbottom: [AppSettings.DEPOT_CASH_CHART] } }
    ]);
  }

  /**
   * Publishes every loaded report to the chart component, whether it is open or not; a chart opened later receives the
   * latest one. Called after each load, so a changed date, the closed positions or a strategy switch refresh the chart.
   */
  protected override changeToOpenChart(): void {
    const title = this.getTitleChart();
    if (title == null) return;
    const summary = <SecurityPositionDynamicGrandSummary<SecurityPositionDynamicGroupSummary<any>>>(
      this.securityPositionSummary
    );
    this.tenantHoldingsChartService.publish({
      title,
      summary,
      assetclassChart: this.securityaccountGroupBase.getChartDefinition(title, summary),
      rebalancing: !!this.selectedIdAlgoTop
    });
  }

  /** The report of a security account has no variant with cash. */
  protected override getSplitReportGroups(): { portfolio: string; account: string } {
    return { portfolio: this.reportGroup, account: 'assetclasstype' };
  }

  protected override getComponentId(): string {
    return AppSettings.DEPOT_CASH_KEY;
  }

  /** On the portfolio tab a new transaction stays in that portfolio. */
  protected extendTransactionParamData(transactionCallParam: TransactionCallParam): void {
    if (this.portfolio) {
      transactionCallParam.portfolio = this.portfolio;
    }
  }

  protected getOptionalParameters(): OptionalParameters | null {
    return this.idPortfolio == null ? null : { idPortfolio: this.idPortfolio };
  }

  /**
   * Opens the comparison against the hierarchy named in the address, which is how the monitoring card of the dashboard
   * leads here. Without that parameter the report starts with the plain asset class grouping.
   */
  private preselectAlgoTop(): void {
    const idAlgoTop = Number(this.activatedRoute.snapshot.queryParamMap.get('idAlgoTop'));
    if (idAlgoTop) {
      this.selectedIdAlgoTop = idAlgoTop;
      this.securityaccountGroupBase = new SecurityaccountAlgoBucketGroup(this.translateService, this);
      this.createColumns();
    }
  }

  /**
   * The strategy dropdown is only offered where rule based trading is enabled at all, and only when the tenant has at
   * least one strategy: a dropdown whose single entry switches nothing off is noise.
   */
  private loadAlgoTopOptions(): void {
    const features = sessionStorage.getItem(GlobalSessionNames.USE_FEATURES);
    if (!features || JSON.parse(features).indexOf(FeatureType[FeatureType.ALGO]) < 0) {
      return;
    }
    this.algoTopService.getAlgoTopByIdTenantOrderByName().subscribe((algoTops: AlgoTop[]) => {
      if (algoTops.length > 0) {
        this.translateService.get('REBALANCING_NO_STRATEGY').subscribe((noStrategy: string) => {
          this.algoTopOptions = [
            { label: noStrategy, value: null },
            ...algoTops.map((algoTop) => this.algoTopOption(algoTop))
          ];
          this.notifyViewChanged();
        });
      }
    });
  }

  /**
   * A strategy whose comparison the backend would refuse stays visible, so that the user sees it exists, but cannot be
   * chosen; hovering names the first reason.
   */
  private algoTopOption(algoTop: AlgoTop): SelectItem {
    const readiness = algoTop.readiness;
    const blocked = !!readiness && !readiness.readyForRebalancing;
    return {
      label: algoTop.name ?? undefined,
      value: algoTop.idAlgoAssetclassSecurity,
      disabled: blocked,
      title: blocked ? readiness.issues[0]?.message : undefined
    };
  }

  private addRebalancingColumns(): void {
    this.addColumnFeqH(DataType.NumericRaw, 'targetPercentage', true, false, {
      width: 70,
      columnGroupConfigs: [new ColumnGroupConfig('groupTargetPercentage')]
    });
    this.addColumnFeqH(DataType.NumericRaw, 'lowerPercentage', true, false, {
      width: 70,
      columnGroupConfigs: [new ColumnGroupConfig('groupLowerPercentage')]
    });
    this.addColumnFeqH(DataType.NumericRaw, 'upperPercentage', true, false, {
      width: 70,
      columnGroupConfigs: [new ColumnGroupConfig('groupUpperPercentage')]
    });
    this.addColumnFeqH(DataType.NumericRaw, 'actualPercentage', true, false, {
      width: 70,
      columnGroupConfigs: [new ColumnGroupConfig('groupActualPercentage')]
    });
    this.addColumnFeqH(DataType.NumericRaw, 'deviationPercentage', true, false, {
      width: 80,
      templateName: 'greenRed',
      columnGroupConfigs: [new ColumnGroupConfig('groupDeviationPercentage')]
    });
    this.addColumnFeqH(DataType.String, 'recommendedAction', true, false, {
      width: 70,
      translateValues: TranslateValue.NORMAL,
      columnGroupConfigs: [this.translatedRebalancingGroupColumn('groupRecommendedAction')]
    });
    this.internalColumnConfigs.push(
      this.addColumnFeqH(DataType.Numeric, 'recommendedAmount', true, true, {
        width: 90,
        columnGroupConfigs: [new ColumnGroupConfig('groupRecommendedAmount')]
      })
    );
    this.addColumnFeqH(DataType.NumericShowZero, 'recommendedUnits', true, true, {
      width: 70,
      maxFractionDigits: 0
    });
    this.addColumnFeqH(DataType.String, 'recommendationReason', false, true, {
      translateValues: TranslateValue.NORMAL,
      columnGroupConfigs: [this.translatedRebalancingGroupColumn('groupRecommendationReason')]
    });
    this.addColumnFeqH(DataType.NumericRaw, 'parentDeviation', true, false, {
      width: 90,
      columnGroupConfigs: [new ColumnGroupConfig('groupParentDeviation')]
    });
    this.addColumnFeqH(DataType.NumericRaw, 'securityDeviationPercentage', false, true, {
      columnGroupConfigs: [new ColumnGroupConfig('groupSecurityDeviationPercentage')]
    });
    this.addColumnFeqH(DataType.NumericInteger, 'maxTradedSecuritiesPerAssetclass', false, true, {
      columnGroupConfigs: [new ColumnGroupConfig('groupMaxTradedSecuritiesPerAssetclass')]
    });
    this.addColumnFeqH(DataType.Numeric, 'requestedAdjustment', false, true, {
      columnGroupConfigs: [new ColumnGroupConfig('groupRequestedAdjustment')]
    });
    this.addColumnFeqH(DataType.Numeric, 'residual', true, true, {
      columnGroupConfigs: [new ColumnGroupConfig('groupResidual')]
    });
    this.initRebalancingSummaryFields();
  }

  /** Group totals read raw fields, so action and reason tokens need their own translation callback. */
  private translatedRebalancingGroupColumn(field: string): ColumnGroupConfig {
    return new ColumnGroupConfig(field, undefined, (_column, _index, groups, rowIndex) => {
      const key = groups.get(rowIndex)?.[field];
      return key ? this.translateService.instant(key) : '';
    });
  }

  /**
   * Net equity, the cash actually held, gross exposure and the budget are four different answers and are shown as
   * four figures rather than as one total; for a short or margin book they are not close to each other.
   */
  private initRebalancingSummaryFields(): void {
    this.rebalancingSummaryFields = [
      ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'valuationDate', 'VALUATION_DATE'),
      ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'lastCheckpointDate', 'LAST_CHECKPOINT_DATE'),
      ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'nextCheckpointDate', 'NEXT_CHECKPOINT_DATE'),
      ShowRecordConfigBase.createColumnConfig(
        DataType.NumericRaw,
        'overallAllocationMismatchPercentage',
        'OVERALL_ALLOCATION_MISMATCH_PERCENTAGE'
      ),
      ShowRecordConfigBase.createColumnConfig(DataType.NumericRaw, 'topTargetPercentage', 'TOP_TARGET_PERCENTAGE'),
      ShowRecordConfigBase.createColumnConfig(DataType.NumericRaw, 'topLowerPercentage', 'TOP_LOWER_PERCENTAGE'),
      ShowRecordConfigBase.createColumnConfig(DataType.NumericRaw, 'topUpperPercentage', 'TOP_UPPER_PERCENTAGE'),
      ShowRecordConfigBase.createColumnConfig(DataType.NumericRaw, 'topActualPercentage', 'TOP_ACTUAL_PERCENTAGE'),
      ShowRecordConfigBase.createColumnConfig(
        DataType.NumericRaw,
        'topDeviationPercentage',
        'TOP_DEVIATION_PERCENTAGE'
      ),
      ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'grandNetEquityMC', 'NET_EQUITY'),
      ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'grandActualCashMC', 'ACTUAL_CASH'),
      ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'grandGrossExposureMC', 'GROSS_EXPOSURE'),
      ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'grandInvestmentBudgetMC', 'INVESTMENT_BUDGET'),
      ShowRecordConfigBase.createColumnConfig(
        DataType.Numeric,
        'grandUnusedTacticalBudgetMC',
        'UNUSED_TACTICAL_BUDGET'
      ),
      ShowRecordConfigBase.createColumnConfig(DataType.NumericRaw, 'toleranceThreshold', 'TOLERANCE_THRESHOLD')
    ];
    const fields = this.rebalancingSummaryFields;
    this.translateService
      .get(fields.map((field) => field.headerKey).filter((key) => key != null))
      .subscribe((translations: { [key: string]: string }) => {
        fields.forEach(
          (field) => (field.headerTranslated = field.headerKey == null ? undefined : translations[field.headerKey])
        );
        this.notifyViewChanged();
      });
  }
}
