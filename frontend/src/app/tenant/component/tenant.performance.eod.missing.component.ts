import { computed, signal, Component, OnInit, inject } from '@angular/core';

import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';
import moment from 'moment';
import { MenuItem } from '@openng/optimus-ui/api';
import { ButtonModule } from '@openng/optimus-ui/button';
import { ContextMenuModule } from '@openng/optimus-ui/contextmenu';
import { PanelModule } from '@openng/optimus-ui/panel';
import { SelectModule } from '@openng/optimus-ui/select';
import { Subscription } from 'rxjs';
import { Historyquote } from '../../entities/historyquote';
import { Security } from '../../entities/security';
import { TimeSeriesQuotesService } from '../../historyquote/service/time.series.quotes.service';
import { BaseSettings } from '../../lib/base.settings';
import { FullyearcalendarLibComponent } from '../../lib/fullyearcalendar/fullyearcalendar-lib.component';
import { RangeSelectDays } from '../../lib/fullyearcalendar/Interface/range.select.days';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { HelpIds } from '../../lib/help/help.ids';
import { IGlobalMenuAttach } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { DataChangedService } from '../../lib/maintree/service/data.changed.service';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { HoldingService } from '../../performanceperiod/service/holding.service';
import { BusinessHelper } from '../../shared/helper/business.helper';
import { CalendarNavigation } from '../../tradingcalendar/component/calendar.navigation';
import { MissingQuotesWithSecurities } from '../model/missing.quotes.with.securities';
import type { MissingPriceReasonName } from '../../shared/types/missing.price.reason';
import { TenantPerformanceEodMissingTableComponent } from './tenant-performance-eod-missing-table.component';
import type { OpenPositionAfterActiveTo } from '../model/open-position-after-active-to';
import { TenantOpenPositionAfterActiveToTableComponent } from './tenant-open-position-after-active-to-table.component';

/**
 * Displays an annual calendar with a table of missing EOD courses.
 */
@Component({
  template: `
    <div
      class="data-container"
      (click)="onComponentClick($event)"
      (contextmenu)="onRightClick($event)"
      #cmDiv
      [class]="{
        'active-border': isActivated(),
        'passiv-border': !isActivated()
      }">
      <p-panel>
        <p-header>
          <h5>{{ 'MISSING_DAY_CALENDAR_MARK' | translate }}</h5>
        </p-header>
        <label class="small-padding control-label" for="idYearSelect">{{ 'YEAR' | translate }}</label>
        <p-select
          id="idYearSelect"
          [options]="possibleYears()"
          [ngModel]="selectedYear()"
          (onChange)="yearChanged($event)" />
        <ng-fullyearcalendar-lib [locale]="locale" [underline]="underline()" [yearCalendarData]="yearCalendarData()" />
        <p-footer>
          <div class="ui-dialog-buttonpane ui-widget-content flexRight gap-2">
            @if (containsYear(yearCalendarData().year - 1)) {
              <p-button (click)="addMinusYear(-1)">
                <i class="pi pi-angle-left me-2"></i>
                {{ yearCalendarData().year - 1 }}
              </p-button>
            }
            @if (containsYear(yearCalendarData().year + 1)) {
              <p-button (click)="addMinusYear(1)">
                {{ yearCalendarData().year + 1 }}
                <i class="pi pi-angle-right ms-2"></i>
              </p-button>
            }
          </div>
        </p-footer>
      </p-panel>
      <tenant-performance-eod-missing-table
        [securities]="securities()"
        [selectedDayIdSecurities]="selectedDayIdSecurities()"
        [countIdSecurityMissingsMap]="missingQuotesWithSecurities()?.countIdSecurityMissingsMap ?? {}"
        [selectionReset]="missingTableSelectionReset()"
        (changedSecurity)="handleChangedMissingSecurity($event)" />
      @if (openPositionsAfterActiveTo().length) {
        <tenant-open-position-after-active-to-table
          [openPositions]="openPositionsAfterActiveTo()"
          [selectionReset]="openTableSelectionReset()"
          (changedOpenPosition)="handleChangedOpenPosition($event)" />
      }

      @if (contextMenuItems().length) {
        <p-contextMenu #contextMenu [model]="contextMenuItems()" [target]="cmDiv" appendTo="body" />
      }
    </div>
  `,
  imports: [
    FormsModule,
    TranslateModule,
    PanelModule,
    SelectModule,
    ButtonModule,
    ContextMenuModule,
    FullyearcalendarLibComponent,
    TenantPerformanceEodMissingTableComponent,
    TenantOpenPositionAfterActiveToTableComponent
  ]
})
export class TenantPerformanceEodMissingComponent extends CalendarNavigation implements IGlobalMenuAttach, OnInit {
  private timeSeriesQuotesService = inject(TimeSeriesQuotesService);
  private holdingService = inject(HoldingService);
  private messageToastService = inject(MessageToastService);
  private router = inject(Router);
  private dataChangedService = inject(DataChangedService);

  readonly missingQuotesWithSecurities = signal<MissingQuotesWithSecurities | null>(null);
  readonly securities = computed(() => {
    const report = this.missingQuotesWithSecurities();
    return [
      ...(report?.securities ?? []),
      ...(report?.currencypairs ?? []).map((cp) => ({ ...cp, currency: cp.toCurrency }) as unknown as Security)
    ];
  });
  allMissingDays: Date[] = [];
  securityMissingDays: Date[] = [];
  selectedDayByUser: Date | null = null;
  readonly selectedDayIdSecurities = signal<number[]>([]);
  foundDayMarkedRange = false;
  selectedSecurity: Security | null = null;
  /**
   * Holdings still open after the end of their security, listed in a table of their own so the redemption or sale to
   * book is named; the calendar marks their days orange. Read once, because they do not depend on the selected year.
   */
  readonly openPositionsAfterActiveTo = signal<OpenPositionAfterActiveTo[]>([]);
  /** Counters that clear the selection of one table when a row of the other one is selected. */
  readonly missingTableSelectionReset = signal(0);
  readonly openTableSelectionReset = signal(0);

  private readDataSub?: Subscription;

  constructor() {
    super(['yellow']);
  }

  ngOnInit(): void {
    this.dataChangedService.dateChanged$.pipe(takeUntilDestroyed(this.destroyRef)).subscribe((processedActionData) => {
      if (processedActionData.data instanceof Historyquote && processedActionData.action === ProcessedAction.UPDATED) {
        this.readData(true);
      }
    });
    this.readData(false);
    this.holdingService
      .getOpenPositionsAfterActiveTo()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((openPositions) => this.openPositionsAfterActiveTo.set(openPositions));
  }

  readData(yearChange: boolean): void {
    this.readDataSub?.unsubscribe();
    this.readDataSub = this.holdingService
      .getMissingQuotesWithSecurities(this.yearCalendarData().year)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((mqws: MissingQuotesWithSecurities) => {
        this.clearDaySelection(this.selectedDayByUser);
        this.missingQuotesWithSecurities.set(mqws);
        // Securities and currency pairs share one table, because a day without an exchange rate is as unusable for the
        // performance report as a day without a security quote. The pair carries no 'currency' of its own, so the
        // quote currency stands in for it and keeps the price chart of the context menu working.
        this.allMissingDays = Object.keys(mqws.dateSecurityMissingMap).map((day) => new Date(day));
        this.markGroundDays(this.allMissingDays);
        if (!yearChange) {
          const currentYear = moment().year();
          // A tenant without holdings has no first trading day, but still displays the current year's calendar.
          const firstYear = mqws.firstEverTradingDay ? moment(mqws.firstEverTradingDay).year() : currentYear;
          this.setYearsBoundaries(firstYear, currentYear);
        }
      });
  }

  /**
   * Marks the days on which a held instrument has no price. Red: at least one of these prices can still be loaded.
   * Orange: none can, because the instrument is held outside its active range, has no period price or its exchange
   * calendar is not updated; the tooltip names each such instrument with its reason. Both kinds can be selected, so
   * the table marks the instruments of the day.
   */
  markGroundDays(days: Date[]): void {
    const report = this.missingQuotesWithSecurities();
    const dates = days.map((day, i): RangeSelectDays => {
      const date = this.getZeroTimeDate(day);
      const key = moment(date).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE);
      const reasons = report?.dateSecurityReasonMap?.[key] ?? {};
      const ids = report?.dateSecurityMissingMap[key] ?? [];
      return {
        id: i,
        start: date,
        end: date,
        color: ids.every((id) => reasons[id] != null) ? 'orange' : 'red',
        tooltip: this.getReasonTooltip(reasons),
        select: (range: RangeSelectDays, ranges: RangeSelectDays[]) => this.onDayPlusSelect(range, ranges)
      };
    });
    this.yearCalendarData.update((data) => ({ ...data, dates }));
  }

  /**
   * Names every instrument of a day whose price cannot be loaded, with the translated reason.
   *
   * @param reasons - the reasons of one day, keyed by instrument id
   * @returns the tooltip text, or undefined when every price of the day can still be loaded
   */
  private getReasonTooltip(reasons: { [idSecuritycurrency: number]: MissingPriceReasonName }): string | undefined {
    const securities = this.securities();
    const texts = Object.entries(reasons).map(([id, reason]) => {
      const name = securities.find((security) => security.idSecuritycurrency === Number(id))?.name ?? id;
      return `${name}: ${this.translateService.instant(reason)}`;
    });
    return texts.length ? texts.join('; ') : undefined;
  }

  override getEditMenu(): MenuItem[] | null {
    return null;
  }

  /**
   * Callback to unmark a day.
   */
  onRangeSelect(range: RangeSelectDays, ranges: RangeSelectDays[]): void {
    !this.foundDayMarkedRange && this.clearDaySelection(this.selectedDayByUser);
    this.foundDayMarkedRange = false;
  }

  onDayPlusSelect(range: RangeSelectDays, ranges: RangeSelectDays[]) {
    this.foundDayMarkedRange =
      ranges.length === 2 && this.securityMissingDays.some((date) => date.getTime() === range.start.getTime());
    this.clearCalendarFromTableSelection();
    if (ranges.length === 1 || this.foundDayMarkedRange) {
      if (this.selectedDayByUser) {
        // Remove existing marked day
        this.addRemoveOnOffDay(this.selectedDayByUser);
      }
      this.addRemoveOnOffDay(range.start);
      this.selectedDayByUser = range.start;
      this.selectedDayIdSecurities.set(
        this.missingQuotesWithSecurities()?.dateSecurityMissingMap[
          moment(range.start).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE)
        ] ?? []
      );
    }
  }

  /** A row of the missing-quote table was selected or unselected; only one table keeps a selection. */
  handleChangedMissingSecurity(security: Security | null): void {
    if (security) {
      this.openTableSelectionReset.update((counter) => counter + 1);
    }
    this.handleChangedSecurity(security);
  }

  /** A row of the table of open positions after the end was selected or unselected. */
  handleChangedOpenPosition(openPosition: OpenPositionAfterActiveTo | null): void {
    if (openPosition) {
      this.missingTableSelectionReset.update((counter) => counter + 1);
    }
    this.handleChangedSecurity(openPosition?.security ?? null);
  }

  handleChangedSecurity(security: Security | null): void {
    this.selectedSecurity = security;
    this.resetMenu();
    this.clearDaySelection(this.selectedDayByUser);
    this.clearCalendarFromTableSelection();
    const id = security?.idSecuritycurrency;
    if (id != null) {
      Object.entries(this.missingQuotesWithSecurities()?.dateSecurityMissingMap ?? {}).forEach(
        ([date, idsSecurity]) => {
          if (idsSecurity.indexOf(id) >= 0) {
            const tradingDay = new Date(date);
            tradingDay.setHours(0, 0, 0, 0);
            this.securityMissingDays.push(tradingDay);
          }
        }
      );
    }
    this.addRemoveDays(this.securityMissingDays);
  }

  clearCalendarFromTableSelection(): void {
    this.addRemoveDays(this.securityMissingDays);
    this.securityMissingDays = [];
  }

  getHelpContextId(): string {
    return HelpIds.HELP_PORTFOLIOS_MISSING_EOD;
  }

  protected override getMenuShowOptions(): MenuItem[] {
    let menuItems: MenuItem[] = [];
    if (this.selectedSecurity?.idSecuritycurrency != null) {
      menuItems = menuItems.concat(
        this.timeSeriesQuotesService.getMenuItems(
          this.selectedSecurity.idSecuritycurrency,
          this.selectedSecurity.currency ?? null,
          false
        )
      );
      menuItems.push(...BusinessHelper.getUrlLinkMenus(this.selectedSecurity));
    }
    return super.getMenuShowOptions().concat(menuItems);
  }

  protected override getContextMenuItems(showMenu: MenuItem[], editMenu: MenuItem[] | null): MenuItem[] {
    return showMenu.slice(1);
  }

  private clearDaySelection(day: Date | null): void {
    if (this.selectedDayByUser && day != null) {
      this.selectedDayByUser = null;
      this.selectedDayIdSecurities.set([]);
      this.addRemoveOnOffDay(day);
    }
  }
}
