import { requireFormControl } from '../../dynamic-form/models/form-control-access';
import { requireInitialized } from '../../helper/required-state';
import { Component, inject, input, OnInit, signal } from '@angular/core';
import {
  getAvailableMessageCodes,
  getRequestableKindNames,
  getRevocableKindNames,
  GTNetMessageCodeType,
  MessageVisibility,
  MsgCallParam,
  shouldShowWaitDaysApply
} from '../model/gnet.message';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { MessageToastService } from '../../message/message.toast.service';
import { HelpIds } from '../../help/help.ids';
import { AppHelper } from '../../helper/app.helper';
import { ClassDescriptorInputAndShow } from '../../dynamicfield/field.descriptor.input.and.show';
import { DynamicFieldHelper } from '../../helper/dynamic.field.helper';
import { TranslateHelper } from '../../helper/translate.helper';
import { FieldConfig } from '../../dynamic-form/models/field.config';
import { SelectOptionsHelper } from '../../helper/select.options.helper';
import { DynamicFieldModelHelper } from '../../helper/dynamic.field.model.helper';
import { BaseParam } from '../../entities/base.param';
import { Helper } from '../../helper/helper';
import { SimpleFormEditBase } from '../../edit/simple.form.edit.base';
import { InfoLevelType } from '../../message/info.leve.type';
import { ProcessedActionData } from '../../types/processed.action.data';
import { ProcessedAction } from '../../types/processed.action';
import { GNetService } from '../service/gnet.service';
import { GNetWithMessages, MsgRequest } from '../model/gnet';
import { MultiTargetMsgRequest } from '../model/multi-target-msg-request';
import { BaseSettings } from '../../base.settings';
import { DataType } from '../../dynamic-form/models/data.type';
import moment from 'moment';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { DynamicFormComponent } from '../../dynamic-form/containers/dynamic-form/dynamic-form.component';

/**
 * Crate a new GNet message. A message can not be changed.
 */
@Component({
  selector: 'gnet-message-edit',
  imports: [DialogModule, DynamicFormComponent, TranslateModule],
  template: `
    <p-dialog
      header="{{ 'GT_NET_MESSAGE_SEND' | translate }}"
      [visible]="visibleDialog()"
      [style]="{ width: '500px' }"
      (onShow)="onShow($event)"
      (onHide)="onHide($event)"
      [modal]="true">
      @if (kindsWithoutAgreement()) {
        <p>{{ 'GT_NET_REVOKE_NO_AGREEMENT_NOTE' | translate: { kinds: kindsWithoutAgreement() } }}</p>
      }
      <dynamic-form
        [config]="config"
        [formConfig]="formConfig"
        [translateService]="translateService"
        #form="dynamicForm"
        (submitBt)="submit($event)" />
    </p-dialog>
  `
})
export class GNetMessageEditComponent extends SimpleFormEditBase implements OnInit {
  public translateService: TranslateService = inject(TranslateService);
  private messageToastService: MessageToastService = inject(MessageToastService);
  private gnetService: GNetService = inject(GNetService);

  readonly msgCallParam = input.required<MsgCallParam>();
  /**
   * Translated names of the revocable kinds whose queries go on after a revocation because they need no agreement, empty
   * when there is nothing to point out.
   */
  protected readonly kindsWithoutAgreement = signal('');
  private readonly MESSAGE_CODE = 'messageCode';
  private readonly VISIBILITY = 'visibility';
  private classDescriptorInputAndShows?: ClassDescriptorInputAndShow;

  constructor() {
    super(HelpIds.HELP_GT_NET_SETUP);
  }

  ngOnInit(): void {
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 4, this.helpLink.bind(this));
    this.config = [
      DynamicFieldHelper.createFieldSelectStringHeqF(this.MESSAGE_CODE, true),
      DynamicFieldHelper.createFieldSelectStringHeqF(this.VISIBILITY, false, {
        invisible: true
      }),
      DynamicFieldHelper.createFieldInputNumberHeqF('waitDaysApply', false, 4, 0, false, { invisible: true }),
      DynamicFieldHelper.createFieldTextareaInputStringHeqF('message', BaseSettings.FID_MAX_LETTERS, false),
      DynamicFieldHelper.createSubmitButton('SEND')
    ];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config);
  }

  protected override initialize(): void {
    requireFormControl(this.configObject[this.MESSAGE_CODE]).enable();
    this.valueChangedOnMessageCode();
    this.initializeVisibilityField();
    const msgCallParam = this.msgCallParam();
    if (msgCallParam.validResponseCodes?.length) {
      // Response mode: only show valid response codes for the request
      this.configObject[this.MESSAGE_CODE].valueKeyHtmlOptions = SelectOptionsHelper.createHtmlOptionsFromEnum(
        this.translateService,
        GTNetMessageCodeType,
        msgCallParam.validResponseCodes.map((code) => GTNetMessageCodeType[code]),
        false
      );

      // If only one response code available, auto-select it and disable the dropdown
      if (msgCallParam.validResponseCodes.length === 1) {
        const singleCode = msgCallParam.validResponseCodes[0];
        const codeKey = GTNetMessageCodeType[singleCode];
        requireFormControl(this.configObject[this.MESSAGE_CODE]).setValue(codeKey);
        requireFormControl(this.configObject[this.MESSAGE_CODE]).disable();
        // Show waitDaysApply only if configured for this message type
        this.configObject.waitDaysApply.invisible = !shouldShowWaitDaysApply(singleCode);
      } else {
        // Multiple response codes - waitDaysApply visibility will be updated when code is selected
        this.configObject.waitDaysApply.invisible = true;
      }
    } else if (msgCallParam.gnetMessage) {
      this.configObject[this.MESSAGE_CODE].valueKeyHtmlOptions = SelectOptionsHelper.createHtmlOptionsFromEnum(
        this.translateService,
        GTNetMessageCodeType,
        [GTNetMessageCodeType[msgCallParam.gnetMessage.messageCode as keyof typeof GTNetMessageCodeType]],
        false
      );
      requireFormControl(this.configObject[this.MESSAGE_CODE]).setValue(msgCallParam.gnetMessage[this.MESSAGE_CODE]);
    } else {
      // State-aware filtering: only show codes valid for the current relationship state
      const availableCodes = getAvailableMessageCodes(msgCallParam);
      this.configObject[this.MESSAGE_CODE].valueKeyHtmlOptions = SelectOptionsHelper.createHtmlOptionsFromEnum(
        this.translateService,
        GTNetMessageCodeType,
        availableCodes.map((code) => GTNetMessageCodeType[code]),
        false
      );

      // Pre-select message code if provided (e.g., from admin messages component)
      if (msgCallParam.preselectedMessageCode != null) {
        const codeKey = GTNetMessageCodeType[msgCallParam.preselectedMessageCode];
        requireFormControl(this.configObject[this.MESSAGE_CODE]).setValue(codeKey);
      }
    }
  }

  /**
   * Initializes the visibility field based on context:
   * - New thread (no replyTo): Show visibility dropdown with ALL_USERS and ADMIN_ONLY options
   * - Reply to ADMIN_ONLY thread: Force to ADMIN_ONLY, field disabled
   * - Reply to ALL_USERS thread: Show dropdown, default to ALL_USERS
   */
  private initializeVisibilityField(): void {
    // Set up visibility options
    this.configObject[this.VISIBILITY].valueKeyHtmlOptions = SelectOptionsHelper.createHtmlOptionsFromEnum(
      this.translateService,
      MessageVisibility,
      [MessageVisibility[MessageVisibility.ALL_USERS], MessageVisibility[MessageVisibility.ADMIN_ONLY]],
      false
    );

    const msgCallParam = this.msgCallParam();
    if (msgCallParam.replyTo != null && msgCallParam.parentVisibility != null) {
      // Reply mode - check parent visibility
      if (msgCallParam.parentVisibility === MessageVisibility.ADMIN_ONLY) {
        // Parent is ADMIN_ONLY: force reply to ADMIN_ONLY, disable field
        requireFormControl(this.configObject[this.VISIBILITY]).setValue(
          MessageVisibility[MessageVisibility.ADMIN_ONLY]
        );
        requireFormControl(this.configObject[this.VISIBILITY]).disable();
        this.configObject[this.VISIBILITY].invisible = false;
      } else {
        // Parent is ALL_USERS: allow choice, default to ALL_USERS
        requireFormControl(this.configObject[this.VISIBILITY]).setValue(MessageVisibility[MessageVisibility.ALL_USERS]);
        requireFormControl(this.configObject[this.VISIBILITY]).enable();
        this.configObject[this.VISIBILITY].invisible = false;
      }
    } else {
      // New thread - default to ADMIN_ONLY for admin messages, visibility shown when admin message selected
      requireFormControl(this.configObject[this.VISIBILITY]).setValue(MessageVisibility[MessageVisibility.ADMIN_ONLY]);
      requireFormControl(this.configObject[this.VISIBILITY]).enable();
      // Visibility will be shown/hidden based on message code selection
    }
  }

  private valueChangedOnMessageCode(): void {
    requireFormControl(this.configObject[this.MESSAGE_CODE])
      .valueChanges.pipe(this.untilDialogClosed())
      .subscribe((messageCode: GTNetMessageCodeType) => {
        this.createViewFromSelectedEnum(messageCode);
        this.updateVisibilityFieldDisplay(messageCode);
        this.updateWaitDaysApplyDisplay(messageCode);
      });
  }

  /**
   * Shows/hides the waitDaysApply field based on message code.
   * Only shown in response mode for message types that support delayed application.
   */
  private updateWaitDaysApplyDisplay(messageCode: GTNetMessageCodeType | string): void {
    // Only relevant in response mode
    if (!this.msgCallParam().validResponseCodes?.length) {
      return;
    }
    this.configObject.waitDaysApply.invisible = !shouldShowWaitDaysApply(messageCode);
  }

  /**
   * Shows the visibility field for admin message codes, hides it otherwise.
   * Admin message codes: GT_NET_ADMIN_MESSAGE_SEL_C, GT_NET_ADMIN_MESSAGE_ALL_C
   */
  private updateVisibilityFieldDisplay(messageCode: GTNetMessageCodeType | string): void {
    // Don't override visibility display if we're in reply mode (already handled)
    const msgCallParam = this.msgCallParam();
    if (msgCallParam.replyTo != null && msgCallParam.parentVisibility != null) {
      return;
    }
    const codeName = typeof messageCode === 'string' ? messageCode : GTNetMessageCodeType[messageCode];
    const isAdminMessage = codeName?.startsWith('GT_NET_ADMIN_MESSAGE') ?? false;
    this.configObject[this.VISIBILITY].invisible = !isAdminMessage;
  }

  private createViewFromSelectedEnum(gnetMessageCodeType: string | GTNetMessageCodeType): void {
    let formDef = this.msgCallParam().formDefinitions[gnetMessageCodeType];
    // Data request and data revoke: the entityKinds MultiSelect only offers the kinds that can be requested or revoked
    const codeName =
      typeof gnetMessageCodeType === 'string' ? gnetMessageCodeType : GTNetMessageCodeType[gnetMessageCodeType];
    const target = this.msgCallParam().targetGNet;
    const kindNames =
      !target || !formDef
        ? null
        : codeName === 'GT_NET_DATA_REQUEST_SEL_RR_C'
          ? getRequestableKindNames(target, this.msgCallParam().exchangeKindTypes)
          : codeName === 'GT_NET_DATA_REVOKE_SEL_C'
            ? getRevocableKindNames(target, this.msgCallParam().exchangeKindTypes)
            : null;
    this.kindsWithoutAgreement.set(
      codeName === 'GT_NET_DATA_REVOKE_SEL_C' && kindNames ? this.translateKindsWithoutAgreement(kindNames) : ''
    );
    if (kindNames) {
      // Clone the form definition to avoid mutating the cached original
      formDef = {
        ...formDef,
        fieldDescriptorInputAndShows: formDef.fieldDescriptorInputAndShows.map((fd) =>
          fd.fieldName === 'entityKinds' ? { ...fd, enumValues: kindNames } : fd
        )
      };
    }
    this.classDescriptorInputAndShows = formDef;
    this.createDynamicInputFields();
  }

  private translateKindsWithoutAgreement(kindNames: string[]): string {
    return this.msgCallParam()
      .exchangeKindTypes.filter((kind) => !kind.requiresGrant && kindNames.includes(kind.name))
      .map((kind) => this.translateService.instant(kind.name))
      .join(', ');
  }

  private createDynamicInputFields(): void {
    const fieldConfig: FieldConfig[] = <FieldConfig[]>(
      DynamicFieldModelHelper.createFieldsFromClassDescriptorInputAndShow(
        this.translateService,
        requireInitialized(this.classDescriptorInputAndShows, 'GNetMessageEditComponent.classDescriptorInputAndShows'),
        '',
        false
      )
    );

    // Preserve current visibility state before recreating form controls
    const previousConfig = this.configObjectIfInitialized;
    const currentVisibility = previousConfig?.[this.VISIBILITY]?.formControl?.value;
    const visibilityWasDisabled = previousConfig?.[this.VISIBILITY]?.formControl?.disabled ?? false;
    const visibilityWasInvisible = previousConfig?.[this.VISIBILITY]?.invisible ?? true;
    const visibilityOptions = previousConfig?.[this.VISIBILITY]?.valueKeyHtmlOptions;

    // Keep messageCode, visibility, waitDaysApply (first 3), add dynamic fields, then message and submit (last 2)
    this.config = [...this.config.slice(0, 3), ...fieldConfig, ...this.config.slice(-2)];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config);

    // Restore visibility field state after form recreation
    if (visibilityOptions) {
      this.configObject[this.VISIBILITY].valueKeyHtmlOptions = visibilityOptions;
    }
    if (currentVisibility != null) {
      requireFormControl(this.configObject[this.VISIBILITY]).setValue(currentVisibility);
    }
    if (visibilityWasDisabled) {
      requireFormControl(this.configObject[this.VISIBILITY]).disable();
    }
    this.configObject[this.VISIBILITY].invisible = visibilityWasInvisible;
    // The template binds the replaced config array
    this.viewChanged();

    if (this.msgCallParam().gnetMessage) {
      setTimeout(() => this.setExistingModel());
    }
  }

  private setExistingModel(): void {
    const params = this.msgCallParam();
    const message = params.gnetMessage;
    if (!message) return;
    const dynamicModel = DynamicFieldModelHelper.createAndSetValuesInDynamicModel(
      params.formDefinitions,
      this.MESSAGE_CODE,
      message.gnetMessageParamMap,
      // A code without payload model has no form definition, e.g. a server list request
      this.classDescriptorInputAndShows?.fieldDescriptorInputAndShows ?? [],
      true
    );
    this.form().transferBusinessObjectToForm(dynamicModel);
  }

  submit(value: { [name: string]: any }): void {
    // Get messageCode from form control directly (disabled controls are excluded from value)
    const messageCode = value[this.MESSAGE_CODE] ?? requireFormControl(this.configObject[this.MESSAGE_CODE]).value;

    // Include visibility - get from form control if disabled (disabled controls are excluded from value)
    const visibility = value[this.VISIBILITY] ?? requireFormControl(this.configObject[this.VISIBILITY]).value;
    const gnetMessageParamMap = this.getMessageParam(value);

    // Multi-target mode: use submitMsgToMultiple for batch delivery
    const msgCallParam = this.msgCallParam();
    const targetIds = msgCallParam.targetIds?.slice();
    if (targetIds && targetIds.length > 0) {
      const multiRequest = new MultiTargetMsgRequest(targetIds, value.message, visibility);
      multiRequest.gnetMessageParamMap = gnetMessageParamMap;

      this.gnetService.submitMsgToMultiple(multiRequest).subscribe({
        next: (gnetWithMessages: GNetWithMessages) => {
          // Single target: sent synchronously, multiple targets: queued for background delivery
          if (targetIds.length === 1) {
            this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'GT_NET_ADMIN_MESSAGE_SENT');
          } else {
            this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'GT_NET_ADMIN_MESSAGE_QUEUED', {
              count: targetIds.length
            });
          }
          this.closeDialog.emit(new ProcessedActionData(ProcessedAction.CREATED, gnetWithMessages));
        },
        error: () => (this.configObject.submit.disabled = false)
      });
    } else {
      // Single-target or reply mode: use standard submitMsg
      const msgRequest = new MsgRequest(msgCallParam.idGNet, msgCallParam.replyTo, messageCode, value.message);
      msgRequest.gnetMessageParamMap = gnetMessageParamMap;
      if (value.waitDaysApply != null) {
        msgRequest.waitDaysApply = value.waitDaysApply;
      }
      if (visibility != null && !this.configObject[this.VISIBILITY].invisible) {
        msgRequest.visibility = visibility;
      }
      this.gnetService.submitMsg(msgRequest).subscribe({
        next: (gnetWithMessages: GNetWithMessages) => {
          this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'MSG_RECORD_SAVED', {
            i18nRecord: 'GT_NET_MESSAGE'
          });
          this.closeDialog.emit(new ProcessedActionData(ProcessedAction.CREATED, gnetWithMessages));
        },
        error: () => (this.configObject.submit.disabled = false)
      });
    }
  }

  private getMessageParam(value: { [name: string]: any }): {
    [key: string]: BaseParam;
  } {
    const gnetMessageParamMap: { [key: string]: BaseParam } = {};
    const valuesFlatten = Helper.flattenObject(value);
    this.classDescriptorInputAndShows &&
      this.classDescriptorInputAndShows.fieldDescriptorInputAndShows.forEach((fDIAS) => {
        let paramValue = valuesFlatten[fDIAS.fieldName];
        // Convert arrays (from MultiSelect/EnumSet) to comma-separated string for backend storage
        if (Array.isArray(paramValue)) {
          paramValue = paramValue.join(',');
        } else if (
          paramValue instanceof Date &&
          (DataType[fDIAS.dataType as keyof typeof DataType] === DataType.DateString ||
            DataType[fDIAS.dataType as keyof typeof DataType] === DataType.DateNumeric)
        ) {
          paramValue = moment(paramValue).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE);
        }
        gnetMessageParamMap[fDIAS.fieldName] = new BaseParam(paramValue);
      });
    return gnetMessageParamMap;
  }
}
