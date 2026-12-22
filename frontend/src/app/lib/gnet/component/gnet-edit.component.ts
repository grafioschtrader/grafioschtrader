import { Component, ElementRef, OnInit, signal, viewChild, input, inject } from '@angular/core';
import { SimpleEntityEditBase } from '../../edit/simple.entity.edit.base';
import {
  AcceptRequestTypes,
  ExchangeKindTypeInfo,
  GNet,
  GNetCallParam,
  GNetEntity,
  GNetServerOnlineStatusTypes,
  GNetServerStateTypes
} from '../model/gnet';
import { TranslateModule } from '@ngx-translate/core';
import { HelpIds } from '../../help/help.ids';
import { GNetService } from '../service/gnet.service';
import { AppHelper } from '../../helper/app.helper';
import { ValueKeyHtmlSelectOptions } from '../../dynamic-form/models/value.key.html.select.options';
import { DynamicFieldHelper } from '../../helper/dynamic.field.helper';
import { TranslateHelper } from '../../helper/translate.helper';
import { SelectOptionsHelper } from '../../helper/select.options.helper';
import { DataType } from '../../dynamic-form/models/data.type';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { ButtonModule } from '@openng/optimus-ui/button';
import { SignalDynamicFormComponent } from '../../dynamic-form/signal/signal-dynamic-form.component';
import { metadata, SchemaPathTree } from '@angular/forms/signals';
import { FIELD_DISPLAY } from '../../dynamic-form/signal/signal-form.model';

import { FieldConfig } from '../../dynamic-form/models/field.config';
import { EditableTableComponent } from '../../datashowbase/editable-table.component';
import { InfoLevelType } from '../../message/info.leve.type';
import { ProcessedActionData } from '../../types/processed.action.data';
import { ProcessedAction } from '../../types/processed.action';
import { ColumnConfig, EditInputType, TranslateValue } from '../../datashowbase/column.config';
import { ShowRecordConfigBase } from '../../datashowbase/show.record.config.base';
import { Helper } from '../../helper/helper';
import { BaseSettings } from '../../base.settings';

interface GNetFormModel {
  timeZone: string | null;
}

/**
 * Add or modify a GTNet entity with EditableTableComponent for entity configurations.
 * Almost all attributes can be changed when entering data for your own server. When settings like dailyRequestLimit,
 * acceptRequest, serverState, or maxLimit are changed during update, these changes are automatically broadcast
 * to all connected peers via GT_NET_SETTINGS_UPDATED_ALL_C.
 * Only domainRemoteName can be entered for a remote instance. The other values are set by the remote instance via GNetMessage.
 *
 * This component uses EditableTableComponent in batch mode to edit all three entity kinds
 * (HISTORICAL_PRICES, LAST_PRICE, SECURITY_METADATA) in a single table.
 */
@Component({
  selector: 'gnet-edit',
  imports: [DialogModule, ButtonModule, SignalDynamicFormComponent, TranslateModule, EditableTableComponent],
  template: `
    <p-dialog
      header="{{ 'GT_NET_NET_AND_MESSAGE' | translate }}"
      [visible]="visibleDialog()"
      [focusOnShow]="false"
      [style]="{ width: '750px' }"
      (onShow)="onShow($event)"
      (onHide)="onHide($event)"
      [modal]="true">
      <signal-dynamic-form
        [config]="config"
        [formConfig]="formConfig"
        [source]="callParam().gnet"
        [rules]="rules"
        #form="signalDynamicForm"
        (submitBt)="submit($event)" />

      @if (callParam().isMyEntry && entityFieldsReady()) {
        <h4 style="margin-top: 1rem; margin-bottom: 0.5rem;">
          {{ 'ENTITY_CONFIGURATIONS' | translate }}
        </h4>
        <editable-table
          #entityTable
          [data]="gnetEntities()"
          [fields]="entityFields"
          [fieldsRevision]="entityFieldsRevision()"
          dataKey="entityKind"
          [batchMode]="true"
          [startInEditMode]="true"
          [showEditColumn]="false"
          [selectionMode]="null"
          [contextMenuEnabled]="false"
          [valueGetterFn]="entityValueGetter"
          [baseLocale]="baseLocale"
          [scrollable]="false"
          [containerClass]="''"
          [stripedRows]="false" />

        <div style="margin-top: 1rem; text-align: right;">
          <p-button [label]="'SAVE' | translate" [disabled]="!form.valid()" (click)="submitAll()">
            <i class="pi pi-check" pButtonIcon></i>
          </p-button>
        </div>
      }
    </p-dialog>
  `
})
export class GNetEditComponent
  extends SimpleEntityEditBase<GNet, SignalDynamicFormComponent<GNetFormModel>>
  implements OnInit
{
  private gnetService: GNetService = inject(GNetService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  readonly callParam = input.required<GNetCallParam>();
  readonly entityTable = viewChild<EditableTableComponent<GNetEntity>>('entityTable');

  private readonly timezones = signal<ValueKeyHtmlSelectOptions[]>([]);
  readonly rules = (p: SchemaPathTree<GNetFormModel>): void => {
    if (this.callParam().isMyEntry)
      metadata(p.timeZone, FIELD_DISPLAY, () => ({ valueKeyHtmlOptions: this.timezones() }));
  };

  private readonly BASE_SETTING = 'BASE_SETTING';

  // Entity table configuration
  entityFields: ColumnConfig[] = [];
  readonly entityFieldsRevision = signal(0);
  /** Entity data with string enum values for dropdown binding */
  readonly gnetEntities = signal<any[]>([]);
  /** True once the entity table headers are translated */
  readonly entityFieldsReady = signal(false);
  /** Stable value getter of the entity table */
  readonly entityValueGetter = (row: GNetEntity, field: ColumnConfig) => this.getEntityValueByPath(row, field);
  baseLocale: { language: string; dateFormat: string };

  // Exchange kind types from backend
  private kindTypes: ExchangeKindTypeInfo[] = [];

  // Dropdown options for entity table
  private acceptRequestOptions: ValueKeyHtmlSelectOptions[] = [];
  private serverStateOptions: ValueKeyHtmlSelectOptions[] = [];

  constructor() {
    super(HelpIds.HELP_GT_NET_SETUP, AppHelper.toUpperCaseWithUnderscore(BaseSettings.G_NET), inject(GNetService));
    this.baseLocale = {
      language: this.gps.getUserLang(),
      dateFormat: this.gps.getCalendarTwoNumberDateFormat().toLocaleLowerCase()
    };
  }

  private kindValueToName(value: number): string {
    return this.kindTypes.find((k) => k.value === value)?.name ?? String(value);
  }

  private kindNameToValue(name: string): number {
    return this.kindTypes.find((k) => k.name === name)?.value ?? -1;
  }

  ngOnInit(): void {
    const callParam = this.callParam();
    const isUpdate = callParam.gnet?.idGNet != null;
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 5, this.helpLink.bind(this));
    this.config = [
      DynamicFieldHelper.createFieldTextareaInputStringHeqF('domainRemoteName', 128, false, {
        fieldsetName: this.BASE_SETTING,
        disabled: isUpdate
      }),
      ...this.editOwnInstance(isUpdate),
      // Only add submit button if NOT isMyEntry (entity table has its own submit)
      ...(this.callParam().isMyEntry ? [] : [DynamicFieldHelper.createSubmitButton()])
    ];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
    if (this.configObject.serverOnline)
      this.configObject.serverOnline.valueKeyHtmlOptions = SelectOptionsHelper.createHtmlOptionsFromEnum(
        this.translateService,
        GNetServerOnlineStatusTypes
      );

    // Setup entity table fields if this is my entry
    if (this.callParam().isMyEntry) {
      this.setupEntityFields();
    }
  }

  private editOwnInstance(isUpdate: boolean): FieldConfig[] {
    return this.callParam().isMyEntry
      ? [
          DynamicFieldHelper.createFieldSelectStringHeqF('timeZone', true, {
            fieldsetName: this.BASE_SETTING
          }),
          DynamicFieldHelper.createFieldCheckboxHeqF('spreadCapability', {
            defaultValue: true,
            fieldsetName: this.BASE_SETTING
          }),
          DynamicFieldHelper.createFieldMinMaxNumberHeqF(DataType.NumericInteger, 'dailyRequestLimit', true, 0, 9999, {
            defaultValue: 1000,
            fieldsetName: this.BASE_SETTING
          }),
          DynamicFieldHelper.createFieldCheckboxHeqF('serverBusy', {
            defaultValue: false,
            fieldsetName: this.BASE_SETTING
          }),
          DynamicFieldHelper.createFieldCheckboxHeqF('allowServerCreation', {
            defaultValue: false,
            fieldsetName: this.BASE_SETTING
          }),
          DynamicFieldHelper.createFieldSelectStringHeqF('serverOnline', true, {
            defaultValue: GNetServerOnlineStatusTypes[GNetServerOnlineStatusTypes.SOS_UNKNOWN],
            fieldsetName: this.BASE_SETTING,
            disabled: isUpdate
          })
        ]
      : [];
  }

  /**
   * Sets up the entity table fields for editing GNetEntity configurations.
   */
  private setupEntityFields(): void {
    // Create dropdown options
    this.acceptRequestOptions = SelectOptionsHelper.createHtmlOptionsFromEnum(
      this.translateService,
      AcceptRequestTypes
    );
    this.serverStateOptions = SelectOptionsHelper.createHtmlOptionsFromEnum(
      this.translateService,
      GNetServerStateTypes
    );

    // entityKind column - ReadOnly, translated
    const entityKindCol = ShowRecordConfigBase.createColumnConfig(
      DataType.String,
      'entityKind',
      'ENTITY_KIND',
      true,
      false,
      { translateValues: TranslateValue.NORMAL, width: 180 }
    );
    entityKindCol.cec = { inputType: EditInputType.ReadOnly };
    this.entityFields.push(entityKindCol);

    // acceptRequest column - Select dropdown with per-row filtering
    const acceptRequestCol = ShowRecordConfigBase.createColumnConfigFeqH(
      DataType.String,
      'acceptRequest',
      true,
      false,
      { translateValues: TranslateValue.NORMAL, width: 150 }
    );
    acceptRequestCol.cec = {
      inputType: EditInputType.Select,
      optionsProviderFn: this.getAcceptRequestOptions.bind(this)
    };
    this.entityFields.push(acceptRequestCol);

    // serverState column - Select dropdown
    const serverStateCol = ShowRecordConfigBase.createColumnConfigFeqH(DataType.String, 'serverState', true, false, {
      translateValues: TranslateValue.NORMAL,
      width: 150
    });
    serverStateCol.cec = {
      inputType: EditInputType.Select,
      valueKeyHtmlOptions: this.serverStateOptions
    };
    this.entityFields.push(serverStateCol);

    // maxLimit column - Number input
    const maxLimitCol = ShowRecordConfigBase.createColumnConfig(
      DataType.NumericInteger,
      'maxLimit',
      'GT_NET_MAX_LIMIT',
      true,
      false,
      { width: 100 }
    );
    maxLimitCol.cec = {
      inputType: EditInputType.Number,
      min: 10,
      max: 999
    };
    this.entityFields.push(maxLimitCol);

    // Translate headers
    this.translateEntityHeaders();
  }

  /**
   * Translates entity table headers.
   */
  private translateEntityHeaders(): void {
    const headerKeys = this.entityFields.map((f) => f.headerKey).filter((key) => key != null);
    this.translateService.get(headerKeys).subscribe((translations) => {
      this.entityFields.forEach((field) => {
        field.headerTranslated = field.headerKey == null ? undefined : translations[field.headerKey] || field.headerKey;
      });
      this.entityFieldsReady.set(true);
    });
  }

  protected override initialize(): void {
    // Focus once after rendering. Optimus' delayed focus can redirect early keystrokes into the URL.
    if (!this.host.nativeElement.matches(':focus-within')) {
      const initialField =
        this.callParam().gnet?.idGNet == null ? this.configObject.domainRemoteName : this.configObject.timeZone;
      initialField.baseInputComponent?.focus();
    }
    if (this.callParam().isMyEntry) {
      this.gps
        .getTimezones()
        .pipe(this.untilDialogClosed())
        .subscribe((timezones: ValueKeyHtmlSelectOptions[]) => {
          this.timezones.set(timezones);
          // Initialize entity table data
          this.initializeEntities();
        });
    }
  }

  /**
   * Initializes the entity table with 3 rows (one per entity kind).
   */
  private initializeEntities(): void {
    const existingEntities = this.callParam().gnet?.gnetEntities || [];

    this.kindTypes = this.callParam().exchangeKindTypes;
    this.gnetEntities.set(this.kindTypes.map((kind) => this.findOrCreateEntity(existingEntities, kind)));

    // Create translated value store for entityKind display
    this.createEntityKindTranslations();
  }

  /**
   * Finds an existing entity or creates a new one with default values.
   */
  private findOrCreateEntity(existing: GNetEntity[], kind: ExchangeKindTypeInfo): any {
    const found = existing.find((e) => e.entityKind === kind.value);
    if (found) {
      // Convert numeric enum values to string keys for dropdown binding
      return {
        ...found,
        acceptRequest:
          typeof found.acceptRequest === 'number' ? AcceptRequestTypes[found.acceptRequest] : found.acceptRequest,
        serverState:
          typeof found.serverState === 'number' ? GNetServerStateTypes[found.serverState] : found.serverState,
        entityKind: typeof found.entityKind === 'number' ? this.kindValueToName(found.entityKind) : found.entityKind
      };
    }

    // Default values for new entity. A kind that only an administrator opens has to start closed, otherwise saving the
    // dialog for another reason would open it.
    return {
      idGNet: this.callParam().gnet?.idGNet,
      entityKind: kind.name,
      acceptRequest:
        AcceptRequestTypes[kind.opensOnlyManually ? AcceptRequestTypes.AC_CLOSED : AcceptRequestTypes.AC_OPEN],
      serverState: GNetServerStateTypes[GNetServerStateTypes.SS_NONE],
      maxLimit: 300
    };
  }

  /**
   * Creates translations for entityKind values.
   */
  private createEntityKindTranslations(): void {
    const entityKindField = this.entityFields.find((f) => f.field === 'entityKind');
    if (entityKindField) {
      const keys = this.kindTypes.map((k) => k.name);
      this.translateService.get(keys).subscribe((translations) => {
        entityKindField.translatedValueMap = {};
        keys.forEach((key) => {
          entityKindField.translatedValueMap[key] = translations[key] || key;
        });
        // Also add $ suffixed field for sorting
        // In place: the editable table in batch mode keeps editing the same row objects
        this.gnetEntities().forEach((entity) => {
          const kindStr =
            typeof entity.entityKind === 'number' ? this.kindValueToName(entity.entityKind) : entity.entityKind;
          (entity as any)['entityKind$'] = translations[kindStr] || kindStr;
        });
        this.entityFieldsRevision.update((revision) => revision + 1);
        this.viewChanged();
      });
    }
  }

  /**
   * Value getter for entity table.
   */
  getEntityValueByPath(row: GNetEntity, field: ColumnConfig): any {
    const value = Helper.getValueByPath(row, field.field);

    // Handle translated values
    if (field.translateValues && field.translatedValueMap) {
      const key = typeof value === 'number' ? this.kindValueToName(value) : value;
      return field.translatedValueMap[key] || key;
    }

    return value;
  }

  /**
   * Provides acceptRequest options based on entity kind.
   * SECURITY_METADATA does not support AC_PUSH_OPEN mode.
   */
  getAcceptRequestOptions(row: any): ValueKeyHtmlSelectOptions[] {
    const entityKind = row.entityKind;
    const kindInfo = this.kindTypes.find((k) => k.name === entityKind || k.value === entityKind);
    const supportsPush = kindInfo?.supportsPush ?? true;

    if (!supportsPush) {
      return this.acceptRequestOptions.filter((opt) => opt.key !== AcceptRequestTypes[AcceptRequestTypes.AC_PUSH_OPEN]);
    }
    return this.acceptRequestOptions;
  }

  /**
   * Submits both the base form and entity table data.
   */
  submitAll(): void {
    // This button is outside the dynamic form, so the form validation must be checked here
    if (!this.form().valid()) {
      return;
    }
    const formValue: Record<string, unknown> = {};
    this.form().cleanMaskAndTransferValuesToBusinessObject(formValue, true);

    // Create the GTNet entity with all data
    const gnet = this.getNewOrExistingInstanceBeforeSave(formValue);

    // Use the service to save
    this.activateWaitStateInButton();
    this.serviceEntityUpdate.update(gnet).subscribe({
      next: (returnEntity) => {
        this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'MSG_RECORD_SAVED', {
          i18nRecord: this.i18nRecord
        });
        this.closeDialog.emit(new ProcessedActionData(ProcessedAction.CREATED, returnEntity));
      },
      error: () => {
        this.deactivateWaitStateInButton();
      }
    });
  }

  protected override getNewOrExistingInstanceBeforeSave(value: { [name: string]: any }): GNet {
    const gnet: GNet = new GNet();
    const callParam = this.callParam();
    Object.assign(gnet, callParam.gnet);

    // Only set domainRemoteName from form value during create (field is disabled during update)
    if (value['domainRemoteName'] !== undefined) {
      gnet.domainRemoteName = value['domainRemoteName'];
    }
    gnet.timeZone = this.gps.getStandardTimeZone();

    if (callParam.isMyEntry) {
      gnet.timeZone = value['timeZone'];
      gnet.spreadCapability = value['spreadCapability'];
      gnet.dailyRequestLimit = Number(this.form().value('dailyRequestLimit'));
      gnet.serverBusy = value['serverBusy'];
      gnet.allowServerCreation = value['allowServerCreation'];
      gnet.serverOnline = GNetServerOnlineStatusTypes[value['serverOnline']] as any;

      // Get entity configurations from the table
      const entities = this.entityTable()?.getData() || this.gnetEntities();
      gnet.gnetEntities = entities.map((entity) => this.convertEntityForSave(entity));
    }

    return gnet;
  }

  /**
   * Converts entity from table format (string enums) to save format (numeric enums).
   */
  private convertEntityForSave(entity: GNetEntity): GNetEntity {
    return {
      idGNetEntity: entity.idGNetEntity,
      idGNet: entity.idGNet ?? this.callParam().gnet?.idGNet,
      entityKind: typeof entity.entityKind === 'string' ? this.kindNameToValue(entity.entityKind) : entity.entityKind,
      serverState:
        typeof entity.serverState === 'string'
          ? GNetServerStateTypes[entity.serverState as keyof typeof GNetServerStateTypes]
          : entity.serverState,
      acceptRequest:
        typeof entity.acceptRequest === 'string'
          ? AcceptRequestTypes[entity.acceptRequest as keyof typeof AcceptRequestTypes]
          : entity.acceptRequest,
      maxLimit: entity.maxLimit,
      gnetConfigEntity: entity.gnetConfigEntity
    };
  }
}
