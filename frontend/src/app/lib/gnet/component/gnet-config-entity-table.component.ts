import { Component, DestroyRef, inject, OnInit, signal, output, input } from '@angular/core';
import { Subscription } from 'rxjs';

import { TableConfigBase } from '../../datashowbase/table.config.base';
import { ExchangeKindTypeInfo, GNetConfigEntity, GNetEntity, SupplierConsumerLogTypes } from '../model/gnet';
import { DataType } from '../../dynamic-form/models/data.type';
import { TranslateValue } from '../../datashowbase/column.config';
import { TranslateModule } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { ConfigurableTableComponent } from '../../datashowbase/configurable-table.component';
import { ContextMenuModule } from '@openng/optimus-ui/contextmenu';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import { ProcessedActionData } from '../../types/processed.action.data';
import { ProcessedAction } from '../../types/processed.action';
import { TranslateHelper } from '../../helper/translate.helper';
import { GNetConfigEntityEditComponent } from './gnet-config-entity-edit.component';
import { BaseSettings } from '../../base.settings';

/**
 * Table component for displaying GNetConfigEntity records within the expandedRow of GNetSetupTableComponent.
 * Shows entity-specific exchange configuration (exchange status, logging, consumer priority).
 * Only displayed when GNetConfigEntity exists for a GNetEntity.
 * Provides context menu for editing supplierLog, consumerLog, and consumerUsage fields.
 */
@Component({
  selector: 'gnet-config-entity-table',
  imports: [
    TranslateModule,
    ConfigurableTableComponent,
    ContextMenuModule,
    TooltipModule,
    GNetConfigEntityEditComponent
  ],
  template: `
    <div class="nested-table-container">
      <h5 class="nested-table-header">
        {{ 'GT_NET_CONFIG_ENTITY_TABLE' | translate }}
      </h5>
      <configurable-table
        [data]="configEntities()"
        [fields]="fields"
        [fieldsRevision]="fieldsRevision()"
        [dataKey]="'idGNetEntity'"
        [selection]="selectedEntity()"
        [contextMenuItems]="contextMenuItems()"
        [contextMenuAppendTo]="'body'"
        [showContextMenu]="canAdministerGNet"
        [containerClass]="{ 'data-container-full': true, 'nested-table': true }"
        [valueGetterFn]="valueGetter"
        (selectionChange)="onSelectionChange($event)" />
    </div>

    @if (visibleDialog()) {
      @if (selectedEntity(); as configEntity) {
        <gnet-config-entity-edit
          [visibleDialog]="visibleDialog()"
          [gnetConfigEntity]="configEntity"
          (closeDialog)="handleCloseDialog($event)" />
      }
    }
  `,
  styles: [
    `
      .nested-table-container {
        margin-bottom: 1rem;
        padding: 0.5rem;
        background-color: color-mix(in srgb, var(--p-text-color) 4%, transparent);
        border-radius: 4px;
      }
      .nested-table-header {
        margin: 0 0 0.5rem 0;
        padding: 0;
        font-size: 0.9rem;
        font-weight: 600;
      }
    `
  ]
})
export class GNetConfigEntityTableComponent extends TableConfigBase implements OnInit {
  readonly gnetEntities = input<GNetEntity[]>([]);
  readonly exchangeKindTypes = input<ExchangeKindTypeInfo[]>([]);
  readonly dataChanged = output<ProcessedActionData>();

  readonly configEntities = signal<GNetConfigEntityDisplay[]>([]);
  readonly selectedEntity = signal<GNetConfigEntityDisplay | null>(null);
  /** Translated context menu of the selected row */
  readonly contextMenuItems = signal<MenuItem[]>([]);
  readonly visibleDialog = signal(false);
  protected readonly canAdministerGNet: boolean;

  /** Translation of the latest menu; a newer menu replaces one that is still being translated */
  private menuSubscription?: Subscription;

  constructor() {
    super();
    this.canAdministerGNet = this.gps.hasRole(BaseSettings.ROLE_ADMIN);
    inject(DestroyRef).onDestroy(() => this.menuSubscription?.unsubscribe());
  }

  ngOnInit(): void {
    this.addColumn(DataType.String, 'entityKind', 'ENTITY', true, false, {
      translateValues: TranslateValue.NORMAL,
      width: 150
    });
    this.addColumn(DataType.NumericInteger, 'maxLimit', 'GT_NET_MAX_LIMIT', true, false);
    this.addColumnFeqH(DataType.Boolean, 'exchange', true, false, {
      templateName: 'check'
    });
    this.addColumnFeqH(DataType.String, 'supplierLog', true, false, {
      translateValues: TranslateValue.NORMAL
    });
    this.addColumnFeqH(DataType.String, 'consumerLog', true, false, {
      translateValues: TranslateValue.NORMAL
    });
    this.addColumnFeqH(DataType.NumericInteger, 'consumerUsage', true, false);

    const configEntities = this.prepareData();
    this.createTranslatedValueStore(configEntities);
    this.configEntities.set(configEntities);
    this.translateHeadersAndColumns();
    this.updateContextMenu();
  }

  private prepareData(): GNetConfigEntityDisplay[] {
    return this.gnetEntities().flatMap((entity) =>
      entity.gnetConfigEntity == null ? [] : [this.createDisplayEntity(entity, entity.gnetConfigEntity)]
    );
  }

  private createDisplayEntity(gnetEntity: GNetEntity, configEntity: GNetConfigEntity): GNetConfigEntityDisplay {
    // Convert numeric enum values to string names for translation
    const kindValue = typeof gnetEntity.entityKind === 'number' ? gnetEntity.entityKind : Number(gnetEntity.entityKind);
    const entityKindName = Number.isNaN(kindValue)
      ? String(gnetEntity.entityKind)
      : (this.exchangeKindTypes().find((kind) => kind.value === kindValue)?.name ?? String(kindValue));

    const supplierLogName =
      typeof configEntity.supplierLog === 'number'
        ? SupplierConsumerLogTypes[configEntity.supplierLog]
        : configEntity.supplierLog;

    const consumerLogName =
      typeof configEntity.consumerLog === 'number'
        ? SupplierConsumerLogTypes[configEntity.consumerLog]
        : configEntity.consumerLog;

    return {
      ...configEntity,
      entityKind: entityKindName,
      supplierLog: supplierLogName,
      consumerLog: consumerLogName,
      maxLimit: gnetEntity.maxLimit
    };
  }

  onSelectionChange(entity: GNetConfigEntityDisplay | GNetConfigEntityDisplay[] | null): void {
    this.selectedEntity.set((Array.isArray(entity) ? entity[0] : entity) ?? null);
    this.updateContextMenu();
  }

  private updateContextMenu(): void {
    const menuItems: MenuItem[] = [];
    if (this.canAdministerGNet && this.selectedEntity()) {
      menuItems.push({
        label: 'EDIT_RECORD|GT_NET_CONFIG_ENTITY_EDIT',
        command: () => this.openEditDialog()
      });
    }
    this.menuSubscription?.unsubscribe();
    this.menuSubscription = TranslateHelper.translateMenuItems$(menuItems, this.translateService).subscribe(
      (translated) => this.contextMenuItems.set(translated)
    );
  }

  private openEditDialog(): void {
    if (this.canAdministerGNet && this.selectedEntity()) {
      this.visibleDialog.set(true);
    }
  }

  handleCloseDialog(processedActionData: ProcessedActionData): void {
    this.visibleDialog.set(false);
    if (processedActionData.action !== ProcessedAction.NO_CHANGE) {
      this.dataChanged.emit(processedActionData);
    }
  }
}

/**
 * Extended interface for display purposes, combining GNetConfigEntity with entity kind information.
 */
export interface GNetConfigEntityDisplay {
  idGNetEntity: number;
  exchange: boolean;
  supplierLog: SupplierConsumerLogTypes | string;
  consumerLog: SupplierConsumerLogTypes | string;
  consumerUsage: number;
  entityKind: string;
  maxLimit?: number;
}
