import { Component, DestroyRef, inject, OnInit, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MenuItem, TreeNode } from '@openng/optimus-ui/api';
import { Observable, Subject, switchMap } from 'rxjs';
import { map } from 'rxjs/operators';
import type { Currencypair } from '../../entities/currencypair';
import type { Security } from '../../entities/security';
import { BaseSettings } from '../../lib/base.settings';
import { ConfigurableTreeTableComponent } from '../../lib/datashowbase/configurable-tree-table.component';
import { TreeTableConfigBase } from '../../lib/datashowbase/tree.table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AuditHelper } from '../../lib/helper/audit.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { IGlobalMenuAttach, PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { HelpIds } from '../../lib/help/help.ids';
import { CurrencypairEditComponent } from '../../shared/securitycurrency/currencypair-edit.component';
import { SecurityEditComponent } from '../../shared/securitycurrency/security-edit.component';
import type { InstrumentDefect, InstrumentDefectGroup } from '../model/instrument-defect';
import { CurrencypairService } from '../service/currencypair.service';
import { InstrumentDefectService } from '../service/instrument-defect.service';
import { SecurityService } from '../service/security.service';

/**
 * One row of the tree: an instrument on the first level, one of its defects on the second. Both levels share the
 * columns; a level leaves the columns empty that it does not use. Texts are translated when the rows are built.
 */
interface DefectRow {
  /** Unique key of the row: the instrument id, followed by the field for a defect. */
  rowKey: string;
  instrumentField: string;
  identifierCause: string | null;
  currencyOldValue: string | null;
  oldUrlExtend: string | null;
  detectedTime: string | null;
  retryCount: number | null;
  privateInstrument: boolean | null;
  /** Set on the instrument level when an edit removed its last defect; the row stays until the next load. */
  resolved: boolean | null;
  group: InstrumentDefectGroup;
  /** The defect of a second level row; null on the instrument level. */
  defect: InstrumentDefect | null;
}

/**
 * Tab of the watchlist root node listing the instruments the user can see whose connector was removed, is no longer
 * available or has exhausted its retries, or whose dividend connector or product link is missing.
 *
 * The user repairs an instrument in its edit dialog, opened from the context menu. A user without the right to edit
 * the instrument creates a change request for its creator instead. After a direct save the tab reads the defects of
 * that instrument again: once none remain, it marks the instrument as resolved and keeps the row until the next load.
 * A stored defect that the user may edit can also be dismissed without a repair.
 *
 * The data is read when the tab opens and on refresh only, not on the events of the watchlists.
 */
@Component({
  template: `
    <div
      class="data-container-full"
      (click)="onComponentClick($event)"
      [class]="{ 'active-border': isActivated(), 'passiv-border': !isActivated() }">
      <configurable-tree-table
        [data]="defectNodes()"
        [fields]="fields"
        [fieldsRevision]="fieldsRevision()"
        dataKey="rowKey"
        [selection]="selectedNode()"
        (selectionChange)="selectedNode.set($event)"
        (nodeSelect)="onNodeSelect($event)"
        (nodeUnselect)="onNodeUnselect()"
        [contextMenuItems]="contextMenuItems()"
        [showContextMenu]="true"
        [contextMenuAppendTo]="'body'"
        [valueGetterFn]="valueGetter">
        <h4 caption>{{ title() }}</h4>
      </configurable-tree-table>
    </div>
    @if (visibleEditSecurityDialog()) {
      <security-edit
        (closeDialog)="handleCloseEditDialog($event)"
        [securityCurrencypairCallParam]="editedSecurity()"
        [visibleEditSecurityDialog]="visibleEditSecurityDialog()" />
    }
    @if (visibleEditCurrencypairDialog()) {
      <currencypair-edit
        (closeDialog)="handleCloseEditDialog($event)"
        [securityCurrencypairCallParam]="editedCurrencypair()"
        [visibleEditCurrencypairDialog]="visibleEditCurrencypairDialog()" />
    }
  `,
  imports: [ConfigurableTreeTableComponent, SecurityEditComponent, CurrencypairEditComponent]
})
export class InstrumentDefectTreeTableComponent extends TreeTableConfigBase implements OnInit, IGlobalMenuAttach {
  private readonly instrumentDefectService = inject(InstrumentDefectService);
  private readonly securityService = inject(SecurityService);
  private readonly currencypairService = inject(CurrencypairService);
  private readonly activePanelService = inject(ActivePanelService);
  private readonly messageToastService = inject(MessageToastService);
  private readonly destroyRef = inject(DestroyRef);

  readonly defectNodes = signal<TreeNode<DefectRow>[]>([]);
  readonly selectedNode = signal<TreeNode<DefectRow> | null>(null);
  readonly contextMenuItems = signal<MenuItem[]>([]);
  readonly title = signal('');

  readonly visibleEditSecurityDialog = signal(false);
  readonly editedSecurity = signal<Security | null>(null);
  readonly visibleEditCurrencypairDialog = signal(false);
  readonly editedCurrencypair = signal<Currencypair | null>(null);

  /** Translated entries of the context menu, prepared once so that the first right click already shows them. */
  private menuTemplate: MenuItem[] = [];
  /** A newer load supersedes the one still running. */
  private readonly loadRequests = new Subject<void>();

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'instrumentField', true, false, { width: 280 });
    this.addColumnFeqH(DataType.String, 'identifierCause', true, false, { width: 200 });
    this.addColumnFeqH(DataType.String, 'currencyOldValue', true, false, { width: 180 });
    this.addColumnFeqH(DataType.String, 'oldUrlExtend', true, false, { width: 260 });
    this.addColumnFeqH(DataType.DateTimeString, 'detectedTime', true, false, { width: 120 });
    this.addColumnFeqH(DataType.NumericInteger, 'retryCount', true, false, { width: 70 });
    this.addColumnFeqH(DataType.Boolean, 'privateInstrument', true, false, { templateName: 'check', width: 60 });
    this.addColumnFeqH(DataType.Boolean, 'resolved', true, false, { templateName: 'check', width: 60 });
    this.prepareTreeTableAndTranslate();

    this.loadRequests
      .pipe(
        switchMap(() => this.instrumentDefectService.getVisibleDefects()),
        switchMap((list) => this.buildNodes(list.groups)),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe((nodes) => {
        this.selectedNode.set(null);
        this.defectNodes.set(nodes);
        this.publishMenu();
      });
    this.translateService
      .get('INSTRUMENT_DEFECTS')
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((text: string) => this.title.set(text));
    this.destroyRef.onDestroy(() => this.activePanelService.destroyPanel(this));
  }

  ngOnInit(): void {
    TranslateHelper.translateMenuItems$(
      [
        {
          label: 'EDIT_RECORD|INSTRUMENT' + BaseSettings.DIALOG_MENU_SUFFIX,
          id: 'edit',
          command: () => this.openEditDialog()
        },
        { label: 'DISMISS_DEFECT', id: 'dismiss', command: () => this.dismissSelectedDefect() },
        { separator: true },
        { label: 'REFRESH', command: () => this.loadData() }
      ],
      this.translateService
    )
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((menuItems) => {
        this.menuTemplate = menuItems;
        this.publishMenu();
      });
    this.loadData();
  }

  loadData(): void {
    this.loadRequests.next();
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  onComponentClick(event: PanelClickEvent): void {
    this.publishMenu();
  }

  onNodeSelect(event: { node: TreeNode<DefectRow> }): void {
    this.selectedNode.set(event.node);
    this.publishMenu();
  }

  onNodeUnselect(): void {
    this.selectedNode.set(null);
    this.publishMenu();
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    return HelpIds.HELP_WATCHLIST_INSTRUMENT_DEFECTS;
  }

  /**
   * After a save the defects of the instrument are read again, unless the save only created a change request for
   * the creator of the instrument: that changes nothing yet.
   */
  handleCloseEditDialog(processedActionData: ProcessedActionData): void {
    const entity: Security | Currencypair | null = this.editedSecurity() ?? this.editedCurrencypair();
    this.visibleEditSecurityDialog.set(false);
    this.visibleEditCurrencypairDialog.set(false);
    this.editedSecurity.set(null);
    this.editedCurrencypair.set(null);
    const id = entity?.idSecuritycurrency;
    if (processedActionData.action !== ProcessedAction.UPDATED || entity == null || id == null) {
      return;
    }
    if (!AuditHelper.hasRightsForEditingOrDeleteAuditable(this.gps, entity)) {
      this.messageToastService.showMessageI18n(InfoLevelType.INFO, 'PROPOSAL_SENT_TO_CREATOR');
      return;
    }
    this.instrumentDefectService
      .getDefectGroup(id)
      .pipe(
        switchMap((group) => this.buildNodes([group])),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe((nodes) => this.replaceGroupNode(id, nodes[0]));
  }

  /** Loads the instrument afresh, so that the dialog edits its current state, and opens the matching dialog. */
  private openEditDialog(): void {
    const group = this.selectedNode()?.data?.group;
    if (!group) {
      return;
    }
    if (group.dtype === 'S') {
      this.securityService
        .getSecurityByIdSecuritycurrency(group.idSecuritycurrency)
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((security) => {
          this.editedSecurity.set(security);
          this.visibleEditSecurityDialog.set(true);
        });
    } else {
      this.currencypairService
        .getCurrencypairByIdSecuritycurrency(group.idSecuritycurrency)
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((currencypair) => {
          this.editedCurrencypair.set(currencypair);
          this.visibleEditCurrencypairDialog.set(true);
        });
    }
  }

  /** Removes the selected stored defect; an instrument without any remaining defect row leaves the tree. */
  private dismissSelectedDefect(): void {
    const row = this.selectedNode()?.data;
    const defect = row?.defect;
    if (!row || !defect?.dismissible) {
      return;
    }
    const id = row.group.idSecuritycurrency;
    this.instrumentDefectService
      .dismiss(id, defect.field)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => {
        this.defectNodes.update((nodes) =>
          nodes
            .map((node) =>
              node.data?.group.idSecuritycurrency === id
                ? { ...node, children: (node.children ?? []).filter((child) => child.data?.rowKey !== row.rowKey) }
                : node
            )
            .filter((node) => (node.children ?? []).length > 0 || node.data?.resolved)
        );
        this.selectedNode.set(null);
        this.publishMenu();
      });
  }

  private replaceGroupNode(id: number, groupNode: TreeNode<DefectRow>): void {
    this.defectNodes.update((nodes) =>
      nodes.map((node) => (node.data?.group.idSecuritycurrency === id ? groupNode : node))
    );
    this.selectedNode.set(null);
    this.publishMenu();
  }

  /** Shows the edit entry only with a selected row and the dismiss entry only on a dismissible defect. */
  private publishMenu(): void {
    const row = this.selectedNode()?.data;
    const menuItems = this.menuTemplate.map((item) => {
      switch (item.id) {
        case 'edit':
          return { ...item, disabled: !row };
        case 'dismiss':
          return { ...item, visible: !!row?.defect?.dismissible };
        default:
          return item;
      }
    });
    this.contextMenuItems.set(menuItems);
    this.activePanelService.activatePanel(this, { showMenu: null, editMenu: menuItems });
  }

  /**
   * Builds the two levels of the tree. The field and cause keys are translated first, so that the rows hold the
   * texts they show and sort by.
   */
  private buildNodes(groups: InstrumentDefectGroup[]): Observable<TreeNode<DefectRow>[]> {
    const keys = new Set<string>(['INSTRUMENT']);
    groups.forEach((group) =>
      group.defects.forEach((defect) => {
        keys.add(defect.field.toUpperCase());
        keys.add(defect.cause);
      })
    );
    return this.translateService
      .get([...keys])
      .pipe(map((texts: Record<string, string>) => groups.map((group) => this.createGroupNode(group, texts))));
  }

  private createGroupNode(group: InstrumentDefectGroup, texts: Record<string, string>): TreeNode<DefectRow> {
    const groupRow: DefectRow = {
      rowKey: String(group.idSecuritycurrency),
      instrumentField: group.name,
      identifierCause: group.isin ?? group.name,
      currencyOldValue: group.currency,
      oldUrlExtend: null,
      detectedTime: null,
      retryCount: null,
      privateInstrument: group.idTenantPrivate != null,
      resolved: group.defects.length === 0,
      group,
      defect: null
    };
    const children: TreeNode<DefectRow>[] = group.defects.map((defect) => ({
      data: {
        rowKey: `${group.idSecuritycurrency}_${defect.field}`,
        instrumentField: texts[defect.field.toUpperCase()] ?? defect.field,
        identifierCause: texts[defect.cause] ?? defect.cause,
        currencyOldValue: defect.oldValue,
        oldUrlExtend: defect.oldUrlExtend,
        detectedTime: defect.detectedTime,
        retryCount: defect.retryCount,
        privateInstrument: null,
        resolved: null,
        group,
        defect
      },
      leaf: true
    }));
    return { data: groupRow, children, expanded: true, leaf: children.length === 0 };
  }
}
