import { Component, computed, input, OnInit } from '@angular/core';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import type { PpAnalysisResult } from '../model/pp-analysis-result';

/** Each table instance owns its columns and sorts a projection, leaving the session response unchanged. */
@Component({
  selector: 'pp-analysis-table',
  imports: [ConfigurableTableComponent],
  template: `<configurable-table
    [data]="displayRows()"
    [fields]="fields"
    [fieldsRevision]="fieldsRevision()"
    [customSortFn]="customSorter"
    [multiSortMeta]="multiSortMeta"
    [valueGetterFn]="valueGetter"
    [baseLocale]="baseLocale"
    [paginator]="displayRows().length > 20"
    [scrollable]="false"
    [contextMenuAppendTo]="'body'" />`
})
export class PpAnalysisTableComponent extends TableConfigBase implements OnInit {
  readonly result = input.required<PpAnalysisResult>();
  readonly section = input.required<'accounts' | 'securities' | 'findings' | 'counts'>();
  readonly displayRows = computed(() => {
    const data = this.result();
    switch (this.section()) {
      case 'accounts':
        return data.portfolios.flatMap((p) =>
          p.accounts.map((a) => ({
            ...a,
            portfolio: p.name,
            frequent: p.frequentCurrency,
            kind: this.translateService.instant(a.depot ? 'SECURITYACCOUNT' : 'CASHACCOUNT')
          }))
        );
      case 'securities':
        return data.securities.map((s) => ({
          ...s,
          ...s.split,
          candidates: s.candidates
            .map((c) => (c.proposed ? '✓ ' : '') + c.name + ' (' + c.currency + ', #' + c.idSecuritycurrency + ')')
            .join(', ')
        }));
      case 'findings':
        return data.findings.map((f) => ({
          ...f,
          severity: this.translateService.instant(f.error ? 'ERROR' : 'WARNING')
        }));
      case 'counts':
        return data.counts.map((c) => ({ ...c }));
    }
  });

  ngOnInit(): void {
    const column = (field: string, key: string, type = DataType.String) =>
      this.addColumn(type, field, key, true, false);
    switch (this.section()) {
      case 'accounts':
        column('portfolio', 'PORTFOLIO');
        column('frequent', 'PP_FREQUENT');
        column('kind', 'PP_KIND');
        column('name', 'NAME');
        column('currency', 'CURRENCY');
        this.addColumn(DataType.NumericShowZero, 'balance', 'BALANCE', true, false, {
          currencyPrecisionField: 'currency'
        });
        column('negative', 'PP_NEGATIVE', DataType.Boolean);
        column('retired', 'PP_RETIRED', DataType.Boolean);
        break;
      case 'securities':
        column('name', 'SECURITY');
        column('isin', 'ISIN');
        column('ticker', 'TICKER_SYMBOL');
        column('wkn', 'PP_WKN');
        column('currency', 'CURRENCY');
        column('targetCurrency', 'PP_TARGET');
        column('candidates', 'PP_CANDIDATES');
        column('proposal', 'PP_SPLIT');
        column('original', 'PP_ORIGINAL', DataType.NumericInteger);
        column('adjusted', 'PP_ADJUSTED', DataType.NumericInteger);
        column('undecided', 'PP_UNDECIDED', DataType.NumericInteger);
        break;
      case 'findings':
        column('severity', 'PP_KIND');
        column('source', 'SOURCE');
        column('message', 'MESSAGE');
        break;
      case 'counts':
        column('type', 'PP_KIND');
        column('count', 'PP_COUNT', DataType.NumericInteger);
        column('operations', 'PP_OPERATIONS');
    }
    this.prepareTableAndTranslate();
  }
}
