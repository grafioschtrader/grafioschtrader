import { afterNextRender, Component, viewChild, inject } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { SecuritycurrencySearchBase } from './securitycurrency.search.base';
import { SecuritycurrencySearch } from '../../entities/search/securitycurrency.search';
import { SecuritycurrencySearchAndSetTableComponent } from './securitycurrency-search-and-set-table.component';
import { Security } from '../../entities/security';
import { CurrencypairWatchlist } from '../../entities/view/currencypair.watchlist';
import { DynamicFormComponent } from '../../lib/dynamic-form/containers/dynamic-form/dynamic-form.component';
import { DynamicDialogConfig, DynamicDialogRef } from '@openng/optimus-ui/dynamicdialog';
import { SupplementCriteria } from '../model/supplement.criteria';

/** Optional hints supplied by callers that already know the instrument being searched for. */
export interface SecuritycurrencySearchPrefill {
  /** Preferred identifier for the initial query. */
  isin?: string | null;
  /** Fallback description when there is no ISIN. */
  name?: string | null;
  /** Additional identifier shown for manual cross-checking. */
  wkn?: string | null;
}

/** Typed search restrictions and optional query defaults for a dynamic lookup. */
export interface SecuritycurrencySearchData {
  /** Restrict the types of instruments offered by the search. */
  supplementCriteria: SupplementCriteria;
  /** Values supplied by the caller, if available. */
  initial?: SecuritycurrencySearchPrefill;
}

/**
 * Dialog for selecting a security or currency by search criteria.
 * Opened via DialogService.open() as a top-level DynamicDialog to avoid nested dialog z-index issues.
 *
 * Dialog data supplies search restrictions and optional initial identifiers through SecuritycurrencySearchData.
 * The selected security or currency is returned through the dialog's close event.
 *
 * Every opener passes `focusOnShow: false`. The dialog focuses the ISIN itself once its options have arrived; the
 * Optimus default would focus the first input again after the show animation and redirect text the user is already
 * typing into another criterion, for example the name, into the ISIN.
 */
@Component({
  selector: 'securitycurrency-search-and-set',
  template: `
    <p class="big-size">{{ 'SEARCH_DIALOG_HELP' | translate }}</p>
    @if (wkn) {
      <p>{{ 'WKN' | translate }} {{ wkn }}</p>
    }
    <dynamic-form
      [config]="config"
      [formConfig]="formConfig"
      [translateService]="translateService"
      #form="dynamicForm"
      (submitBt)="submit($event)" />
    <br />
    <securitycurrency-search-and-set-table [callBackSetSecurity]="this" [supplementCriteria]="supplementCriteria()" />
  `,
  imports: [TranslateModule, DynamicFormComponent, SecuritycurrencySearchAndSetTableComponent]
})
export class SecuritycurrencySearchAndSetDialogComponent
  extends SecuritycurrencySearchBase
  implements CallBackSetSecurity
{
  private readonly searchData = inject(DynamicDialogConfig<SecuritycurrencySearchData>).data;
  private dynamicDialogRef = inject(DynamicDialogRef);
  /** Optional read-only identifier to compare with search results. */
  readonly wkn = this.searchData?.initial?.wkn;

  // Access child components
  readonly sissdc = viewChild.required(SecuritycurrencySearchAndSetTableComponent);

  constructor() {
    super(false);
    if (this.searchData) this.supplementCriteria.set(this.searchData.supplementCriteria);
    // The form and the result table exist once the dialog has rendered for the first time.
    afterNextRender(() => this.initialize());
  }

  setSecurity(security: Security | CurrencypairWatchlist): void {
    this.dynamicDialogRef.close(security);
  }

  childClearList(): void {
    this.sissdc().clearList();
  }

  childLoadData(securitycurrencySearch: SecuritycurrencySearch): void {
    this.sissdc().loadData(securitycurrencySearch);
  }

  protected override initialize(): void {
    const initial = this.searchData?.initial;
    if (initial) {
      if (initial.isin) this.configObject.isin.defaultValue = initial.isin;
      if (!initial.isin && initial.name) this.configObject.name.defaultValue = initial.name;
    }
    super.initialize();
  }
}

export interface CallBackSetSecurity {
  setSecurity(security: Security | CurrencypairWatchlist): void;
}

export interface CallBackSetSecurityWithAfter {
  setSecurity(security: Security | CurrencypairWatchlist, afterSetSecurity: AfterSetSecurity): void;
}

export interface AfterSetSecurity {
  afterSetSecurity(): void;
}
