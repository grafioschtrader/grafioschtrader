import {
  Component,
  computed,
  DestroyRef,
  effect,
  inject,
  input,
  linkedSignal,
  output,
  signal,
  untracked
} from '@angular/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { Subscription } from 'rxjs';

import { BaseSettings } from '../../../lib/base.settings';
import { ShowRecordConfigBase } from '../../../lib/datashowbase/show.record.config.base';
import { ConfigurableTableComponent } from '../../../lib/datashowbase/configurable-table.component';
import { DataType } from '../../../lib/dynamic-form/models/data.type';
import { TranslateValue } from '../../../lib/datashowbase/column.config';
import { TranslateHelper } from '../../../lib/helper/translate.helper';
import { IGlobalMenuAttach, PanelClickEvent } from '../../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../../lib/mainmenubar/service/active.panel.service';
import type { GTNetSecurityImpGap } from '../model/gtnet-security-imp-gap';
import { GNet } from '../../../lib/gnet/model/gnet';
import { AppHelpIds } from '../../help/help.ids';
import { GapCodeType } from '../model/gap-code.type';

/** Maps numeric gap codes to translation keys */
const GAP_CODE_TRANSLATION_KEYS: { [key: number]: string } = {
  [GapCodeType.ASSET_CLASS]: 'GAP_CODE_ASSET_CLASS',
  [GapCodeType.INTRADAY_CONNECTOR]: 'GAP_CODE_INTRADAY_CONNECTOR',
  [GapCodeType.HISTORY_CONNECTOR]: 'GAP_CODE_HISTORY_CONNECTOR',
  [GapCodeType.DIVIDEND_CONNECTOR]: 'GAP_CODE_DIVIDEND_CONNECTOR',
  [GapCodeType.SPLIT_CONNECTOR]: 'GAP_CODE_SPLIT_CONNECTOR',
  [GapCodeType.TICKER_AMBIGUOUS]: 'GAP_CODE_TICKER_AMBIGUOUS'
};

/** Gaps a generic connector can close; it knows neither dividends nor splits. */
const GENERIC_CONNECTOR_GAPS = [GapCodeType.INTRADAY_CONNECTOR, GapCodeType.HISTORY_CONNECTOR];

/** One row of the table. */
interface DisplayedGap extends Omit<GTNetSecurityImpGap, 'gapCode'> {
  gapCode: string;
  gtNetDomain: string;
  /** Short id of the missing connector the peers can be asked for, null for any other gap. */
  shortId: string | null;
}

/**
 * Standalone component for displaying GTNet security import gaps in a table.
 * Shows what didn't match during the import attempt (asset class, connectors). An administrator can ask the GTNet
 * peers for a missing connector; for everybody else the table has no menu and leaves the clicks to its surroundings.
 */
@Component({
  selector: 'gtnet-security-imp-gap-table',
  template: `
    <configurable-table
      [data]="displayGaps()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      [valueGetterFn]="valueGetter"
      [baseLocale]="baseLocale"
      dataKey="idGtNetSecurityImpGap"
      [selectionMode]="canRequestConnector ? 'single' : null"
      [selection]="selectedGap()"
      (rowSelect)="selectedGap.set($event.data)"
      (rowUnselect)="selectedGap.set(null)"
      [contextMenuEnabled]="canRequestConnector"
      [showContextMenu]="isActivated()"
      [contextMenuItems]="contextMenuItems()"
      [contextMenuAppendTo]="'body'"
      (componentClick)="onComponentClick($event)"
      [containerClass]="
        canRequestConnector
          ? { 'data-container': true, 'active-border': isActivated(), 'passiv-border': !isActivated() }
          : ''
      " />
  `,
  imports: [ConfigurableTableComponent]
})
export class GTNetSecurityImpGapTableComponent extends ShowRecordConfigBase implements IGlobalMenuAttach {
  /**
   * The list of gap records to display.
   */
  readonly gaps = input<GTNetSecurityImpGap[]>([]);
  readonly displayGaps = computed<DisplayedGap[]>(() => {
    const peers = this.gtNetsMap();
    return this.gaps().map((gap) => ({
      ...gap,
      gapCode: GAP_CODE_TRANSLATION_KEYS[gap.gapCode] || 'GAP_CODE_ASSET_CLASS',
      gtNetDomain: peers.get(gap.idGNet)?.domainRemoteName || '?',
      shortId: GENERIC_CONNECTOR_GAPS.includes(gap.gapCode) ? gap.gapMessage : null
    }));
  });

  /**
   * Map of GTNet IDs to GTNet entities for displaying domain names.
   */
  readonly gtNetsMap = input<Map<number, GNet>>(new Map());

  /** Emits the short id of the connector whose offers the administrator wants to see. */
  readonly connectorRequested = output<string>();

  /** The selected row, resolved against the present gaps. */
  readonly selectedGap = linkedSignal<DisplayedGap[], DisplayedGap | null>({
    source: this.displayGaps,
    computation: (gaps, previous) =>
      gaps.find((gap) => gap.idGtNetSecurityImpGap === previous?.value?.idGtNetSecurityImpGap) ?? null
  });
  readonly contextMenuItems = signal<MenuItem[]>([]);

  private readonly activePanelService = inject(ActivePanelService);
  private menuSubscription?: Subscription;

  /** Taking over a connector is up to an administrator and needs GTNet on this installation. */
  readonly canRequestConnector = this.gps.hasRole(BaseSettings.ROLE_ADMIN) && this.gps.useGtnet();

  constructor() {
    super();

    this.addColumn(DataType.String, 'gapCode', 'GAP_CODE', true, false, {
      translateValues: TranslateValue.NORMAL,
      width: 150
    });
    this.addColumn(DataType.String, 'gapMessage', 'GAP_MESSAGE', true, false, {
      width: 300
    });
    this.addColumn(DataType.String, 'gtNetDomain', 'GT_NET_DOMAIN', true, false, { width: 200 });

    this.translateHeadersAndColumns();

    effect(() => {
      this.displayGaps();
      untracked(() => {
        this.createTranslatedValueStore(this.displayGaps());
      });
    });
    inject(DestroyRef).onDestroy(() => {
      this.menuSubscription?.unsubscribe();
      this.activePanelService.destroyPanel(this);
    });
  }

  /** The click that selects a row arrives here after the selection has changed. */
  onComponentClick(event: PanelClickEvent): void {
    if (!this.canRequestConnector || event.consumedGT) return;
    event.consumedGT = true;
    this.resetMenu();
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    return AppHelpIds.HELP_BASEDATA_GT_NET_IMPORT_SECURITY;
  }

  private prepareEditMenu(): MenuItem[] {
    const shortId = this.selectedGap()?.shortId;
    return [
      {
        label: 'CONNECTORS_FROM_GTNET' + BaseSettings.DIALOG_MENU_SUFFIX,
        disabled: !shortId,
        command: () => shortId && this.connectorRequested.emit(shortId)
      }
    ];
  }

  private resetMenu(): void {
    this.menuSubscription?.unsubscribe();
    this.menuSubscription = TranslateHelper.translateMenuItems$(
      this.prepareEditMenu(),
      this.translateService
    ).subscribe((menuItems) => {
      this.contextMenuItems.set(menuItems);
      this.activePanelService.activatePanel(this, { showMenu: null, editMenu: menuItems });
    });
  }
}
