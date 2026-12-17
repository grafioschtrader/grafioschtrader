import { toSignal } from '@angular/core/rxjs-interop';
import { Component, computed, input, OnInit, effect, untracked, signal } from '@angular/core';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { FilterType } from '../../lib/datashowbase/filter.type';
import type { PpAnalysisResult, PpImportReport } from '../model/pp-analysis-result';

/** Shows one read-only section of the initial analysis, the listing evidence or the final booking report. */
@Component({
  selector: 'pp-analysis-table',
  imports: [ConfigurableTableComponent],
  template: `<configurable-table
    [data]="rows()"
    [fields]="fields"
    [fieldsRevision]="fieldsRevision()"
    [customSortFn]="customSorter"
    [multiSortMeta]="multiSortMeta"
    [valueGetterFn]="valueGetter"
    [baseLocale]="baseLocale"
    [hasFilter]="rows().length > 1 && section() !== 'ratios'"
    [paginator]="rows().length > 20"
    [scrollable]="false"
    [contextMenuAppendTo]="'body'" />`
})
export class PpAnalysisTableComponent extends TableConfigBase implements OnInit {
  /** Initial analysis or updated evidence after a listing choice. */
  readonly result = input.required<PpAnalysisResult>();
  /** Fixed section determining the columns of this table instance. */
  readonly section = input.required<'accounts' | 'securities' | 'findings' | 'counts' | 'report' | 'ratios'>();
  /** Overrides initial findings after checking or importing a mapping. */
  readonly report = input<PpImportReport | null>(null);
  /** Detached display rows support GT sorting and translated fields without changing the analysis. */
  readonly rows = signal<object[]>([]);
  private readonly language = toSignal(this.translateService.onLangChange);
  private readonly projection = computed(() => {
    const data = this.result();
    switch (this.section()) {
      case 'report':
        return this.report()?.rows.map((r) => ({ ...r, ...this.booking(r) })) ?? [];
      case 'ratios':
        return data.securities.flatMap((s) => s.ratios.map((r) => ({ ...r, security: s.name })));
      case 'accounts':
        if (this.report()) return this.report()?.accounts.map((a) => ({ ...a, ...a.completion })) ?? [];
        return data.portfolios.flatMap((p) =>
          p.accounts.map((a) => ({
            ...a,
            ...a.completion,
            portfolio: p.name,
            frequentCurrency: p.frequentCurrency,
            accountType: a.depot ? 'SECURITYACCOUNT' : 'CASHACCOUNT'
          }))
        );
      case 'securities':
        return data.securities.flatMap((s) => {
          const instrument = {
            security: s.name,
            isin: s.isin,
            ticker: s.ticker,
            wkn: s.wkn,
            currency: s.currency,
            targetCurrency: s.targetCurrency,
            ...s.split,
            splitBasis: s.split.proposal
          };
          const candidates: (PpAnalysisResult['securities'][number]['candidates'][number] | null)[] = s.candidates
            .length
            ? s.candidates
            : [null];
          return candidates.map((c) => ({
            ...instrument,
            candidate: c ? c.name + ' (' + c.currency + ')' : null,
            proposed: c?.proposed ?? false
          }));
        });
      case 'findings':
        return (this.report()?.findings ?? data.findings).map((f) => ({
          ...f,
          severity: f.error ? 'ERROR' : 'WARNING'
        }));
      case 'counts':
        return data.counts.map((c) => ({ ...this.booking(c), bookingCount: c.count }));
    }
  });

  /** Convert operation lists into GT translation keys. CASH_TRANSFER has a different meaning in GT. */
  private booking(row: Pick<PpImportReport['rows'][number], 'type' | 'operations'>) {
    return {
      bookingType: row.type === 'CASH_TRANSFER' ? 'PP_CASH_TRANSFER' : row.type,
      operations: row.operations
        .split(/[+,]/)
        .filter(Boolean)
        .map((v) => (v.trim() === 'CashAccountTransfer' ? 'PP_CASH_TRANSFER' : v.trim()))
    };
  }

  /** Configure GT field types before preparing translated sort values and filter options. */
  ngOnInit(): void {
    const text = (field: string) => this.addColumnFeqH(DataType.String, field, true, false);
    const integer = (field: string) =>
      this.addColumnFeqH(DataType.NumericShowZero, field, true, false, { minFractionDigits: 0, maxFractionDigits: 0 });
    const category = (field: string) =>
      this.addColumnFeqH(DataType.String, field, true, false, {
        translateValues: TranslateValue.NORMAL,
        filterType: FilterType.withOptions
      });
    const operations = () =>
      this.addColumnFeqH(DataType.String, 'operations', true, false, {
        translateValues: TranslateValue.UPPER_CASE_ARRAY_TO_COMMA_SEPERATED
      });
    switch (this.section()) {
      case 'report':
        this.addColumnFeqH(DataType.DateString, 'date', true, false);
        category('bookingType');
        text('security');
        operations();
        category('status');
        text('message');
        text('uuid');
        break;
      case 'ratios':
        text('security');
        this.addColumnFeqH(DataType.DateString, 'date', true, false);
        this.addColumnFeqH(DataType.NumericRaw, 'factor', true, false);
        text('uuid');
        break;
      case 'accounts':
        if (!this.report()) {
          text('portfolio');
          text('frequentCurrency');
          category('accountType');
        }
        text('name');
        text('currency');
        this.addColumnFeqH(DataType.NumericShowZero, 'balance', true, false, { currencyPrecisionField: 'currency' });
        this.addColumnFeqH(DataType.Boolean, 'negative', true, false, { templateName: 'check' });
        if (
          this.result().portfolios.some((p) => p.accounts.some((a) => a.completion || a.platform)) ||
          this.result().securities.some((s) => s.excludable) ||
          this.report()?.accounts.length
        ) {
          text('platform');
          for (const key of ['funding', 'deposit', 'withdrawal']) {
            integer(key + 'Count');
            this.addColumnFeqH(DataType.NumericShowZero, key + 'Sum', true, false, {
              currencyPrecisionField: 'currency'
            });
          }
        } else this.addColumnFeqH(DataType.Boolean, 'retired', true, false, { templateName: 'check' });
        break;
      case 'securities':
        text('security');
        text('isin');
        text('ticker');
        text('wkn');
        text('currency');
        text('targetCurrency');
        text('candidate');
        this.addColumnFeqH(DataType.Boolean, 'proposed', true, false, { templateName: 'check' });
        category('splitBasis');
        integer('original');
        integer('adjusted');
        integer('undecided');
        break;
      case 'findings':
        category('severity');
        text('source');
        text('message');
        break;
      case 'counts':
        category('bookingType');
        integer('bookingCount');
        operations();
    }
    this.prepareTableAndTranslate();
    effect(
      () => {
        const source = this.projection();
        this.language();
        untracked(() => {
          const rows = source.map((row) => ({ ...row }));
          this.fields.forEach((field) => {
            if (field.translateValues) field.translatedValueMap = {};
          });
          this.translateHeadersAndColumns();
          this.createTranslatedValueStoreAndFilterField(rows);
          this.prepareFilter(rows);
          this.rows.set(rows);
        });
      },
      { injector: this.injector }
    );
  }
}
