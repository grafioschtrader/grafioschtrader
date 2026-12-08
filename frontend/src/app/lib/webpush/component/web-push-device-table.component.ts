import { Component, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { Subscription } from 'rxjs';
import { CrudMenuOptions, TableCrudSupportMenu } from '../../datashowbase/table.crud.support.menu';
import { ConfigurableTableComponent } from '../../datashowbase/configurable-table.component';
import { DataType } from '../../dynamic-form/models/data.type';
import { HelpIds } from '../../help/help.ids';
import { ProcessedActionData } from '../../types/processed.action.data';
import { WebPushDevice } from '../model/web-push-device';
import { WebPushDeviceService } from '../service/web-push-device.service';
import { WebPushDeviceEditDialogComponent } from './web-push-device-edit-dialog.component';

/**
 * The devices of the user that receive Web Push notifications. A device is added only on the device itself, in the
 * mobile application; here it can be renamed, switched to the full text, or deleted — for example a lost phone,
 * without having it at hand.
 */
@Component({
  selector: 'web-push-device-table',
  imports: [ConfigurableTableComponent, TranslateModule, ButtonModule, WebPushDeviceEditDialogComponent],
  template: `
    @if (selectedEntity(); as selected) {
      <div style="display: flex; gap: 0.5rem; align-items: center; margin-bottom: 0.75rem">
        <p-button [label]="'EDIT' | translate" severity="secondary" (onClick)="handleEditEntity(selected)" />
        <p-button [label]="'DELETE' | translate" severity="danger" (onClick)="handleDeleteEntity(selected)" />
      </div>
    }
    <configurable-table
      [data]="entityList()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      [dataKey]="entityKeyName"
      selectionMode="single"
      [(selection)]="selectedEntity"
      [multiSortMeta]="multiSortMeta"
      [customSortFn]="customSorter"
      [valueGetterFn]="valueGetter"
      [baseLocale]="baseLocale"
      [scrollable]="false"
      [showContextMenu]="!!contextMenuItems()"
      [contextMenuItems]="contextMenuItems()"
      [contextMenuAppendTo]="'body'"
      (componentClick)="onComponentClick($event)" />
    @if (visibleDialog() && callParam; as device) {
      <web-push-device-edit-dialog
        [visibleDialog]="visibleDialog()"
        [device]="device"
        (closeDialog)="handleCloseDialog($event)" />
    }
  `
})
export class WebPushDeviceTableComponent extends TableCrudSupportMenu<WebPushDevice> {
  private readonly webPushDeviceService = inject(WebPushDeviceService);

  callParam: WebPushDevice | null = null;
  private readDataSub?: Subscription;

  constructor() {
    super(WebPushDeviceService.WEB_PUSH_SUBSCRIPTION, inject(WebPushDeviceService), [
      CrudMenuOptions.Allow_Edit,
      CrudMenuOptions.Allow_Delete
    ]);
    // The device list identifies a device by "id", not by the column name of the entity
    this.entityKeyName = 'id';
    this.addColumnFeqH(DataType.String, 'deviceName', true, false);
    // Own keys: the application bundle already uses PLATFORM and FAILURE_COUNT for other meanings
    this.addColumn(DataType.String, 'platform', 'PUSH_PLATFORM', true, false);
    this.addColumnFeqH(DataType.Boolean, 'fullContent', true, false, { templateName: 'check' });
    this.addColumnFeqH(DataType.DateTimeString, 'createdAt', true, false);
    this.addColumnFeqH(DataType.DateTimeString, 'lastSeenAt', true, false);
    this.addColumnFeqH(DataType.DateTimeString, 'lastSuccessAt', true, false);
    this.addColumn(DataType.NumericInteger, 'failureCount', 'PUSH_FAILURE_COUNT', true, false);
    this.multiSortMeta.push({ field: 'createdAt', order: 1 });
    this.prepareTableAndTranslate();
  }

  protected override readData(): void {
    this.readDataSub?.unsubscribe();
    this.readDataSub = this.webPushDeviceService
      .getAll()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((rows) => {
        this.entityList.set(rows);
        this.createTranslatedValueStoreAndFilterField(rows);
        this.refreshSelectedEntity();
        if (!this.selectedEntity() && this.isActivated()) this.resetMenu(null);
      });
  }

  override handleCloseDialog(processedActionData: ProcessedActionData): void {
    super.handleCloseDialog(processedActionData);
    this.callParam = null;
  }

  protected override prepareCallParam(entity: WebPushDevice | null): void {
    this.callParam = entity;
  }

  /** Every device in this table belongs to the signed-in user. */
  protected override hasRightsForUpdateEntity(_: WebPushDevice): boolean {
    return true;
  }

  protected override hasRightsForDeleteEntity(_: WebPushDevice): boolean {
    return true;
  }

  override getHelpContextId(): string {
    return HelpIds.HELP_INTRO_SETTINGS;
  }
}
