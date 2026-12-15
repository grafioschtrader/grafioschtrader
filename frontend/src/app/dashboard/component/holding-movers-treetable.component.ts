import { AppSettings } from '../../shared/app.settings';
import { Component, output, input, computed, effect, untracked } from '@angular/core';
import { TreeNode } from '@openng/optimus-ui/api';
import { TreeTableConfigBase } from '../../lib/datashowbase/tree.table.config.base';
import { ConfigurableTreeTableComponent } from '../../lib/datashowbase/configurable-tree-table.component';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import {
  HoldingMoversBranch,
  HoldingMoversRanking,
  HoldingMoversRow,
  rowKey,
  showDirection
} from '../model/holding.movers';

/**
 * One of the two orderings of a movers card: a branch per period, its positions beneath it.
 *
 * <p>
 * Each position shows the move of the session and the open gain or loss since entry, each as percentage and as amount
 * in the client currency under a shared group header, which keeps the columns narrow. The instrument cell names the
 * direction where it matters - always for CFD and forex, otherwise for a short position - and a separate column names
 * the portfolio when the card separates portfolios. A card narrower than the columns scrolls horizontally rather than
 * squeezing the figures.
 * </p>
 *
 * <p>
 * The component is instantiated twice per card with the same branches and a different {@link ranking}, which is why the
 * ordering is chosen by input rather than computed here - both tables show the same figures and can only differ in
 * their sequence.
 * </p>
 */
@Component({
  selector: 'holding-movers-treetable',
  imports: [ConfigurableTreeTableComponent],
  template: `
    <configurable-tree-table
      [data]="treeNodes()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="nodeKey"
      [enableSort]="false"
      [scrollable]="true"
      [scrollHeight]="scrollHeight()"
      [valueGetterFn]="valueGetter"
      (nodeExpand)="onBranchToggled($event, true)"
      (nodeCollapse)="onBranchToggled($event, false)" />
  `,
  host: { '[style.--movers-min-width.px]': 'minWidth()' },
  styles: [
    `
      :host {
        display: block;
      }

      :host ::ng-deep .p-treetable-wrapper {
        overflow-x: auto;
      }

      /* Fixed layout fits the columns into the card; the minimum keeps them readable and lets the wrapper scroll */
      :host ::ng-deep .p-treetable-wrapper > table {
        min-width: var(--movers-min-width);
      }
    `
  ]
})
export class HoldingMoversTreetableComponent extends TreeTableConfigBase {
  /** Branches in display order, as delivered by the server. */
  readonly branches = input<HoldingMoversBranch[]>([]);

  /** Which of the two per-branch orderings this table renders. */
  readonly ranking = input<HoldingMoversRanking>('byPercentage');

  /** Currency of the amount columns; a movers card reports one currency for the whole client. */
  readonly currency = input<string>();

  /** Whether a row stands for an instrument in one portfolio, which adds the portfolio column. */
  readonly groupByPortfolio = input(false);

  /** Branch codes the reader has open, owned by the card so both tables of a card open together. */
  readonly expanded = input<string[]>([]);

  /** Height at which the table starts to scroll, so a card cannot grow past its neighbours. */
  readonly scrollHeight = input('220px');

  /** Emits the branch code and its new state when the reader opens or closes a branch. */
  readonly expandedChange = output<{
    branch: string;
    open: boolean;
  }>();

  readonly treeNodes = computed(() => this.branches().map((branch) => this.branchNode(branch)));

  /** Sum of the visible column widths, below which the table scrolls instead of squeezing its columns. */
  readonly minWidth = computed(
    () =>
      HoldingMoversTreetableComponent.FIXED_WIDTH +
      (this.groupByPortfolio() ? HoldingMoversTreetableComponent.PORTFOLIO_WIDTH : 0)
  );

  private static readonly NAME_WIDTH = 150;
  private static readonly PORTFOLIO_WIDTH = 100;
  private static readonly PERCENTAGE_WIDTH = 64;
  private static readonly AMOUNT_WIDTH = 90;
  private static readonly FIXED_WIDTH =
    HoldingMoversTreetableComponent.NAME_WIDTH +
    2 * (HoldingMoversTreetableComponent.PERCENTAGE_WIDTH + HoldingMoversTreetableComponent.AMOUNT_WIDTH);

  /** Group headers above the percentage and amount of the session move and of the open position. */
  private static readonly CHANGE_GROUP = 'DASHBOARD_MOVERS_CHANGE_PERCENTAGE';
  private static readonly OPEN_GROUP = 'DASHBOARD_MOVERS_OPEN';

  /** Fields of the open position, whose missing value is shown as a dash rather than left blank. */
  private static readonly OPEN_FIELDS = ['openGainLossPercentage', 'openGainLossMC'];

  constructor() {
    super();
    this.addColumn(DataType.String, 'name', 'DASHBOARD_MOVERS_INSTRUMENT', true, false, {
      width: HoldingMoversTreetableComponent.NAME_WIDTH,
      fieldValueFN: this.instrumentLabel.bind(this),
      cellTooltipFN: this.instrumentTooltip.bind(this)
    });
    this.addColumn(DataType.String, 'portfolioName', 'PORTFOLIO', false, false, {
      width: HoldingMoversTreetableComponent.PORTFOLIO_WIDTH
    });
    this.addPercentageColumn('changePercentage', HoldingMoversTreetableComponent.CHANGE_GROUP);
    this.addAmountColumn('amountMC', HoldingMoversTreetableComponent.CHANGE_GROUP);
    this.addPercentageColumn('openGainLossPercentage', HoldingMoversTreetableComponent.OPEN_GROUP);
    this.addAmountColumn('openGainLossMC', HoldingMoversTreetableComponent.OPEN_GROUP);
    this.prepareTreeTableAndTranslate();

    effect(() => {
      this.currency();
      untracked(() => {
        this.requireColumnConfigByField('amountMC').fixedCurrency = this.currency();
        this.requireColumnConfigByField('openGainLossMC').fixedCurrency = this.currency();
        this.notifyViewChanged();
      });
    });
    effect(() => {
      const visible = this.groupByPortfolio();
      untracked(() => {
        this.requireColumnConfigByField('portfolioName').visible = visible;
        this.notifyViewChanged();
      });
    });
    effect(() => {
      this.treeNodes();
      untracked(() => {
        this.createTranslateValuesStoreForTranslation(this.treeNodes());
      });
    });
  }

  /**
   * A percentage column under a group header, with its own gain and loss colour. The group names the figure, so the
   * column header is only the percent sign and the column stays narrow.
   */
  private addPercentageColumn(field: string, headerGroupKey: string): void {
    this.addColumn(DataType.Numeric, field, 'DASHBOARD_MOVERS_PERCENT', true, false, {
      gainLossColor: true,
      width: HoldingMoversTreetableComponent.PERCENTAGE_WIDTH,
      templateName: 'greenRed',
      headerGroupKey,
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION
    });
  }

  /** An amount column in the client currency under a group header, with its own gain and loss colour. */
  private addAmountColumn(field: string, headerGroupKey: string): void {
    this.addColumn(DataType.Numeric, field, 'AMOUNT', true, false, {
      gainLossColor: true,
      width: HoldingMoversTreetableComponent.AMOUNT_WIDTH,
      templateName: 'greenRed',
      headerGroupKey
    });
  }

  /**
   * Shows a dash for an open figure of a position that could not be determined, so it is not read as an empty cell or
   * as zero. Branch and reason nodes, which carry no position, stay blank.
   */
  override getValueByPath(dataobject: any, field: ColumnConfig) {
    if (
      HoldingMoversTreetableComponent.OPEN_FIELDS.includes(field.field) &&
      dataobject?.idSecuritycurrency != null &&
      dataobject[field.field] == null
    ) {
      return '–';
    }
    return super.getValueByPath(dataobject, field);
  }

  /**
   * Builds one branch and its instruments. The branch node carries the counts and dates rather than a figure of its
   * own: a period has no single move, and summing the rows would invent one.
   */
  private branchNode(branch: HoldingMoversBranch): TreeNode {
    const rows = branch[this.ranking()] ?? [];
    return {
      data: {
        nodeKey: branch.branch,
        name: this.branchLabel(branch),
        changePercentage: null,
        amountMC: null,
        openGainLossPercentage: null,
        openGainLossMC: null,
        branchData: branch
      },
      expanded: this.expanded().includes(branch.branch),
      leaf: false,
      children: rows.length ? rows.map((row) => this.rowNode(branch, row)) : this.reasonNode(branch)
    };
  }

  /**
   * Stands in for the instruments of an empty branch. A branch is normally empty because no market traded that day,
   * which is worth saying; giving it a child also keeps the tree the same shape every day, which is what the
   * remembered expansion state assumes.
   */
  private reasonNode(branch: HoldingMoversBranch): TreeNode[] {
    if (!branch.reasonKey) {
      return [];
    }
    return [
      {
        data: {
          nodeKey: `${branch.branch}:reason`,
          name: this.translateService.instant(branch.reasonKey, { count: branch.omittedCount }),
          changePercentage: null,
          amountMC: null
        },
        leaf: true
      }
    ];
  }

  /**
   * Builds one position. A substituted row keeps the dates it was actually valued over. The key includes the portfolio,
   * because the same instrument appears once per portfolio when the card separates them.
   */
  private rowNode(branch: HoldingMoversBranch, row: HoldingMoversRow): TreeNode {
    return {
      data: { ...row, nodeKey: `${branch.branch}:${rowKey(row)}` },
      leaf: true
    };
  }

  /**
   * Names a branch by its period and the session it measures. The date belongs in the label because the third branch is
   * chosen by the reader and the other two move with the calendar.
   */
  private branchLabel(branch: HoldingMoversBranch): string {
    const period = this.translateService.instant(`DASHBOARD_MOVERS_${branch.branch}`);
    if (branch.branch === 'INTRADAY' || !branch.date) {
      return period;
    }
    return `${period} ${this.getValueByPath({ date: branch.date }, this.dateField)}`;
  }

  /**
   * Names the instrument with the direction where it matters, and marks a row valued over other dates than its branch
   * names, so a longer span is visible in the list itself.
   */
  private instrumentLabel(dataobject: any): string {
    let label = dataobject.name;
    if (dataobject.idSecuritycurrency != null && showDirection(dataobject)) {
      label += ` (${this.translateService.instant('DASHBOARD_MOVERS_' + dataobject.direction)})`;
    }
    return dataobject.substitute ? `${label} *` : label;
  }

  /**
   * Repeats portfolio and direction, which a narrow card may cut off, explains the substitute marker, and for the
   * intraday branch says how old the price behind the row is.
   */
  private instrumentTooltip(dataobject: any): string | null {
    if (dataobject.idSecuritycurrency == null) {
      return null;
    }
    const parts: string[] = [dataobject.name];
    if (dataobject.portfolioName) {
      parts.push(`${this.translateService.instant('PORTFOLIO')}: ${dataobject.portfolioName}`);
    }
    if (showDirection(dataobject)) {
      parts.push(this.translateService.instant('DASHBOARD_MOVERS_' + dataobject.direction));
    }
    if (dataobject.substitute) {
      parts.push(
        dataobject.usedPreviousDate
          ? this.translateService.instant('DASHBOARD_MOVERS_SUBSTITUTE', {
              from: dataobject.usedPreviousDate,
              to: dataobject.usedDate
            })
          : this.translateService.instant('DASHBOARD_MOVERS_STALE', { at: dataobject.usedDate })
      );
    }
    return parts.join(' – ');
  }

  onBranchToggled(event: any, open: boolean): void {
    const node = event?.node ?? event;
    if (node?.data?.nodeKey) {
      this.expandedChange.emit({ branch: node.data.nodeKey, open });
    }
  }

  /** Formats a branch date through the shared date handling rather than a raw pipe. */
  private readonly dateField = TreeTableConfigBase.createColumnConfig(DataType.DateString, 'date', '');
}
