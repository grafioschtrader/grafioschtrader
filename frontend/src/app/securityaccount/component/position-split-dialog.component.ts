import { Component, computed, inject, signal } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { TranslateModule } from '@ngx-translate/core';
import { CheckboxModule } from '@openng/optimus-ui/checkbox';
import { DynamicDialogConfig } from '@openng/optimus-ui/dynamicdialog';
import { forkJoin, map, Observable } from 'rxjs';

import type { PositionAccountUnits } from '../../entities/view/position.account.units';
import type { SecurityPositionSummary } from '../../entities/view/security.position.summary';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import {
  countPortfolios,
  findPosition,
  getOmittedHolders,
  onePerPortfolio,
  PositionSplitRow
} from '../model/position.split';
import { SecurityaccountService } from '../service/securityaccount.service';
import { PositionSplitTableComponent } from './position-split-table.component';

/** Data passed to the dialog by the holdings report. */
export interface PositionSplitDialogData {
  position: SecurityPositionSummary;
  /** The security accounts to split the position into. */
  accounts: PositionAccountUnits[];
  untilDate: Date;
  /** Grouping under which the report of a portfolio is requested. */
  portfolioReportGroup: string;
  /** Grouping under which the report of a security account is requested. */
  accountReportGroup: string;
  fields: ColumnConfig[];
}

/**
 * Splits one position of the client by portfolio, or on request by security account. Each row is taken from the
 * holdings report of that portfolio or account, so it shows the figures the user finds when selecting it in the
 * navigation tree. Accounts that sold out are listed only if the holdings report shows closed positions; otherwise a note
 * names them, since their result is part of the total.
 */
@Component({
  template: `
    @if (canSwitch) {
      <div class="mb-2">
        <p-checkbox
          [ngModel]="perAccount()"
          (ngModelChange)="perAccount.set($event)"
          [binary]="true"
          inputId="splitPerAccount" />
        <label for="splitPerAccount" class="ms-2">{{ 'POSITION_SPLIT_PER_ACCOUNT' | translate }}</label>
      </div>
    }
    <div style="overflow-x: auto">
      <position-split-table
        [rows]="rows()"
        [total]="data.position"
        [reportFields]="data.fields"
        [perAccount]="perAccount()"
        [loading]="rowsResource.isLoading()" />
    </div>
    @if (omittedHolders(); as names) {
      <p class="mt-2 mb-0">{{ 'POSITION_SPLIT_CLOSED_NOTE' | translate: { names } }}</p>
    }
    @if (hasOtherCostBasis()) {
      <p class="mt-2 mb-0">{{ 'POSITION_SPLIT_COST_NOTE' | translate }}</p>
    }
  `,
  imports: [FormsModule, TranslateModule, CheckboxModule, PositionSplitTableComponent]
})
export class PositionSplitDialogComponent {
  private readonly securityaccountService = inject(SecurityaccountService);
  readonly data: PositionSplitDialogData = inject(DynamicDialogConfig).data;

  private readonly accounts = this.data.accounts;
  private readonly portfolioCount = countPortfolios(this.accounts);
  /** Both splits differ only when a portfolio has several accounts; those of a single portfolio split only by account. */
  readonly canSwitch = this.portfolioCount > 1 && this.accounts.length > this.portfolioCount;
  readonly perAccount = signal(this.portfolioCount === 1);

  readonly rowsResource = rxResource({
    params: () => ({ perAccount: this.perAccount() }),
    stream: ({ params }) => this.readRows(params.perAccount)
  });
  readonly rows = computed<PositionSplitRow[]>(() => (this.rowsResource.hasValue() ? this.rowsResource.value() : []));

  /** Former holders without a row; empty when there are none. */
  readonly omittedHolders = computed(() =>
    getOmittedHolders(this.data.position, this.accounts, this.perAccount()).join(', ')
  );

  /**
   * The position of the client draws the cost of a sale from the purchases of all portfolios, a single
   * portfolio only from its own. The gain then splits differently into its realized and unrealized part.
   */
  readonly hasOtherCostBasis = computed(() => {
    const rows = this.rows();
    const unrealized = rows.reduce((sum, row) => sum + row.unrealizedGainLossSecurity, 0);
    return rows.length > 0 && Math.abs(unrealized - this.data.position.unrealizedGainLossSecurity) > 1;
  });

  private readRows(perAccount: boolean): Observable<PositionSplitRow[]> {
    const parts = perAccount ? this.accounts : onePerPortfolio(this.accounts);
    return forkJoin(parts.map((part) => this.readRow(part, perAccount))).pipe(
      map((rows) => rows.filter((row) => row != null))
    );
  }

  private readRow(part: PositionAccountUnits, perAccount: boolean): Observable<PositionSplitRow | null> {
    const { position, untilDate, portfolioReportGroup, accountReportGroup } = this.data;
    const report = perAccount
      ? this.securityaccountService.getPositionSummarySecurityaccount(
          part.idSecurityaccount,
          accountReportGroup,
          true,
          untilDate
        )
      : this.securityaccountService.getSecurityPositionSummaryPortfolio(
          part.idPortfolio,
          portfolioReportGroup,
          true,
          untilDate
        );
    return report.pipe(
      map((summary) => {
        const row = findPosition(summary, position.security.idSecuritycurrency!);
        return row
          ? {
              ...row,
              idSplit: perAccount ? part.idSecurityaccount : part.idPortfolio,
              portfolioName: part.portfolioName,
              securityaccountName: part.securityaccountName
            }
          : null;
      })
    );
  }
}
