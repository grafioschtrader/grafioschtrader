import { Component, computed, inject, input, OnDestroy, output, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { HelpIds } from '../../lib/help/help.ids';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { IGlobalMenuAttach } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { SecurityTransfer } from '../model/security-action.model';
import { SecurityActionService } from '../service/security-action.service';

/**
 * The transfers of securities between the securities accounts of the own tenant, shown below the system actions. The
 * host loads them together with the system actions; here a transfer can only be reversed.
 */
@Component({
  selector: 'security-transfer-table',
  imports: [ConfigurableTableComponent, TranslatePipe],
  template: `
    <div
      class="data-container"
      (click)="publishMenu()"
      [class]="{ 'active-border': isActivated(), 'passiv-border': !isActivated() }">
      <configurable-table
        [data]="rows()"
        [fields]="fields"
        [fieldsRevision]="fieldsRevision()"
        dataKey="idSecurityTransfer"
        [selection]="selected()"
        (selectionChange)="select($event)"
        [valueGetterFn]="valueGetter"
        [baseLocale]="baseLocale"
        [customSortFn]="customSorter"
        [multiSortMeta]="multiSortMeta"
        [paginator]="true"
        [rowsPerPageOptions]="[20, 30, 50, 100]"
        [showContextMenu]="contextMenuItems().length > 0"
        [contextMenuItems]="contextMenuItems()"
        [contextMenuAppendTo]="'body'">
        <h4 caption>{{ 'CLIENT_TRANSFERS' | translate }}</h4>
      </configurable-table>
    </div>
  `
})
export class SecurityTransferTableComponent extends TableConfigBase implements OnDestroy, IGlobalMenuAttach {
  private readonly securityActionService = inject(SecurityActionService);
  private readonly activePanelService = inject(ActivePanelService);
  private readonly messageToastService = inject(MessageToastService);

  readonly transfers = input.required<SecurityTransfer[]>();
  /** Emits when a transfer was reversed, so that the host reads the data again. */
  readonly transferReversed = output<void>();

  /** Copied, because the table sorts its rows in place. */
  readonly rows = computed(() => [...this.transfers()]);
  readonly contextMenuItems = signal<MenuItem[]>([]);
  private readonly selectedId = signal<number | null>(null);
  readonly selected = computed(
    () => this.rows().find((transfer) => transfer.idSecurityTransfer === this.selectedId()) ?? null
  );

  constructor() {
    super();
    this.addColumn(DataType.String, 'security.name', 'NAME', true, false, { width: 250 });
    this.addColumnFeqH(DataType.DateString, 'transferDate', true, false, { width: 80 });
    this.addColumnFeqH(DataType.Numeric, 'units', true, false, { width: 100 });
    // The transfer price; there is no QUOTATION key, PRICE is the label of a price per unit
    this.addColumn(DataType.Numeric, 'quotation', 'PRICE', true, false, { unitPrice: true, width: 100 });
    this.multiSortMeta.push({ field: 'transferDate', order: -1 });
    this.prepareTableAndTranslate();
  }

  ngOnDestroy(): void {
    this.activePanelService.destroyPanel(this);
  }

  select(row: SecurityTransfer | SecurityTransfer[] | null): void {
    const transfer = Array.isArray(row) ? row[0] : row;
    this.selectedId.set(transfer?.idSecurityTransfer ?? null);
    this.publishMenu();
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  onComponentClick(): void {
    this.publishMenu();
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    return HelpIds.HELP_BASEDATA_SECURITY_ACTION;
  }

  publishMenu(): void {
    const transfer = this.selected();
    const editMenu: MenuItem[] = transfer
      ? [{ label: 'REVERSE_TRANSFER', command: () => this.reverse(transfer), disabled: !transfer.reversible }]
      : [];
    TranslateHelper.translateMenuItems(editMenu, this.translateService);
    this.contextMenuItems.set(editMenu);
    this.activePanelService.activatePanel(this, { showMenu: null, editMenu });
  }

  private reverse(transfer: SecurityTransfer): void {
    this.securityActionService.reverseTransfer(transfer.idSecurityTransfer).subscribe(() => {
      this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'REVERSE_TRANSFER_SUCCESS');
      this.selectedId.set(null);
      this.publishMenu();
      this.transferReversed.emit();
    });
  }
}
