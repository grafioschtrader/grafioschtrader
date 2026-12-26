import { requireFieldName, requireFormControl } from '../../models/form-control-access';
import { Component, OnDestroy, output, input, effect, untracked, inject } from '@angular/core';
import { AbstractControl, ReactiveFormsModule, UntypedFormBuilder, UntypedFormGroup } from '@angular/forms';
import { merge, Subscription } from 'rxjs';
import { FormNotifier } from '../../models/form.notifier';
import { FieldConfig } from '../../models/field.config';
import { InputType } from '../../models/input.type';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { FormConfig } from '../../models/form.config';
import { FieldFormGroup, FormGroupDefinition } from '../../models/form.group.definition';
import { FormHelper } from '../../components/FormHelper';
import { Helper } from '../../../helper/helper';
import { businessObjectFieldValue } from '../../models/business-object-value';
import { DYNAMIC_FORM, DynamicFormApi, FormButtonState } from '../../models/dynamic-form-api';

import { DynamicFormLayoutComponent } from './dynamic-form-layout.component';
import { ErrorMessageComponent } from './error-message.compoent';
import { ButtonModule } from '@openng/optimus-ui/button';
import { ButtonNeedsComponent } from '../../components/form-button/button-needs.component';
import { ButtonNeedState, buttonNeedStates, needBars } from '../../models/button-needs';
import { DynamicFieldDirective } from '../../components/dynamic-field/dynamic-field.directive';

/**
 * The form with its label, input fields and buttons.
 */
@Component({
  exportAs: 'dynamicForm',
  selector: 'dynamic-form',
  providers: [{ provide: DYNAMIC_FORM, useExisting: DynamicFormComponent }],
  template: `
    @let rev = notifier.revision();
    <div #actualTarget class="container-fluid dynamic-form-container">
      <form [formGroup]="form" (ngSubmit)="handleSubmit($event)">
        @if (showWithFieldset) {
          @for (fieldsetConfig of fieldsetConfigs; track fieldsetConfig) {
            <fieldset [class]="fieldsetConfig.fieldsetName ? 'out-border' : ''">
              <legend [class]="fieldsetConfig.fieldsetName ? 'out-border-legend' : ''">
                {{ fieldsetConfig.fieldsetName | translate }}
              </legend>
              <div class="row">
                @for (field of fieldsetConfig.fieldConfig; track field) {
                  <dynamic-form-layout
                    [config]="field"
                    [formConfig]="formConfig()"
                    [group]="form"
                    [needBars]="needBars(field)" />
                }
              </div>
            </fieldset>
          }
        } @else {
          <div class="row">
            @for (field of controlsWithGroups; track field) {
              @if ('inputType' in field) {
                <dynamic-form-layout
                  [config]="field"
                  [formConfig]="formConfig()"
                  [group]="form"
                  [needBars]="needBars(field)" />
              } @else {
                <ng-container [formGroupName]="field.formGroupName">
                  @for (childField of field.fieldConfig; track childField) {
                    <dynamic-form-layout
                      [config]="childField"
                      [formConfig]="formConfig()"
                      [group]="requireFormControl(field)"
                      [needBars]="needBars(childField)" />
                  }
                </ng-container>
                <div class="col-12">
                  <error-message [baseFieldFieldgroupConfig]="field" />
                </div>
              }
            }
          </div>
        }

        <button-needs [states]="buttonNeedStates()" [fields]="controlsFlatten" />

        <!-- Buttons -->
        <div class="d-flex align-items-center" [class.ui-widget-content]="!formConfig().nonModal">
          @if (formConfig().helpLinkFN) {
            <p-button [rounded]="true" (click)="helpLink($event)">
              <i class="pi pi-question" pButtonIcon></i>
            </p-button>
          }
          <!-- Wraps long labels onto further lines with a vertical gap instead of letting them collide. -->
          <div class="ms-auto d-flex flex-wrap justify-content-end row-gap-2">
            @for (field of visibleButtons; track field) {
              <dynamicField [config]="field" [formConfig]="formConfig()" [group]="form" />
            }
          </div>
        </div>
      </form>
    </div>
  `,
  imports: [
    ReactiveFormsModule,
    TranslateModule,
    DynamicFormLayoutComponent,
    ErrorMessageComponent,
    ButtonModule,
    DynamicFieldDirective,
    ButtonNeedsComponent
  ]
})
export class DynamicFormComponent implements OnDestroy, DynamicFormApi {
  protected readonly requireFormControl = requireFormControl;
  private _formBuilder = inject(UntypedFormBuilder);

  readonly formConfig = input.required<FormConfig>();
  readonly config = input<FieldFormGroup[]>([]);
  readonly formGroupDefinition = input<FormGroupDefinition>();
  readonly translateService = input<TranslateService>();

  readonly submitBt = output<any>();

  private formState?: {
    form: UntypedFormGroup;
    fieldsetConfigs: FieldsetConfig[];
    showWithFieldset: boolean;
  };

  get form(): UntypedFormGroup {
    return this.requireFormState().form;
  }

  get fieldsetConfigs(): FieldsetConfig[] {
    return this.requireFormState().fieldsetConfigs;
  }

  get showWithFieldset(): boolean {
    return this.requireFormState().showWithFieldset;
  }

  private requireFormState() {
    if (!this.formState) throw new Error('DynamicFormComponent form has not been initialized');
    return this.formState;
  }

  /**
   * Change notification of this form, shared with every FieldConfig of its configuration. Every template of the form
   * reads its revision, so the form re-renders on a configuration or control change even below OnPush components.
   */
  notifier = new FormNotifier();

  /** Events of the current group and its controls; replaced whenever a new group is built. */
  private controlEventsSubscription?: Subscription;

  constructor() {
    effect(() => {
      this.config();
      this.formConfig();
      this.formGroupDefinition();
      this.translateService();
      untracked(() => {
        this.notifier = FormNotifier.instrument(this.config(), this.notifier);
        this.buildForm();
      });
    });
  }

  get formGroups(): FormGroupDefinition[] {
    return this.config().filter((fieldFormGroup: any) => !!fieldFormGroup.formGroupName) as FormGroupDefinition[];
  }

  get controlsWithGroups(): FieldFormGroup[] {
    return this.config().filter(
      (fieldFormGroup: any) =>
        fieldFormGroup.formGroupName || fieldFormGroup.buttonInForm || fieldFormGroup.inputType !== InputType.Pbutton
    );
  }

  get controlsFlatten(): FieldConfig[] {
    return FormHelper.flattenConfigMap(this.config()).filter(({ inputType }) => inputType !== InputType.Pbutton);
  }

  get controls(): FieldConfig[] {
    return FormHelper.getFieldConfigs(this.config()).filter(({ inputType }) => inputType !== InputType.Pbutton);
  }

  get buttons(): FieldConfig[] {
    return FormHelper.getFieldConfigs(this.config()).filter(
      (config) => !config.buttonInForm && config.inputType === InputType.Pbutton
    );
  }

  get visibleButtons(): FieldConfig[] {
    return this.buttons.filter((button) => !button.invisible);
  }

  get submitButton(): FieldConfig | undefined {
    return FormHelper.getFieldConfigs(this.config()).find(
      (config) => config.inputType === InputType.Pbutton && !config.buttonFN
    );
  }

  get changes() {
    return this.form.valueChanges;
  }

  get valid() {
    return this.form.valid;
  }

  /** Values of the enabled controls, nested by group; disabled controls are left out as in every reactive group. */
  get values(): { [name: string]: any } {
    return this.form.value;
  }

  ngOnDestroy(): void {
    this.controlEventsSubscription?.unsubscribe();
  }

  /**
   * Builds the group of the current configuration and observes it. Every event of the group or of one of its
   * controls notifies the form; the controls are observed one by one, because the events of a group do not report
   * every transition of its children, for example a second child becoming touched.
   */
  private buildForm(): void {
    this.formState = {
      form: this.createGroupAndControl(),
      fieldsetConfigs: this.createFieldsetConfigs(),
      showWithFieldset: this.hasFieldset()
    };
    this.controlEventsSubscription?.unsubscribe();
    const controls: AbstractControl[] = [
      this.form,
      ...this.formGroups.map((formGroupDefinition) => formGroupDefinition.formControl),
      ...this.controlsFlatten.map((fieldConfig) => fieldConfig.formControl)
    ].filter((control) => !!control);
    this.controlEventsSubscription = merge(...controls.map((control) => control.events)).subscribe(() =>
      this.notifier.notify()
    );
    this.notifier.notify();
  }

  /**
   * Buttons are not created here!
   */
  createGroupAndControl(): UntypedFormGroup {
    const childGroups: Record<string, UntypedFormGroup> = {};

    this.formGroups.forEach((formGroupDefinition) => {
      formGroupDefinition.formControl = this._formBuilder.group({});

      childGroups[formGroupDefinition.formGroupName] = formGroupDefinition.formControl;
      formGroupDefinition.fieldConfig.forEach((control) =>
        childGroups[formGroupDefinition.formGroupName].addControl(
          requireFieldName(control),
          this.createControl(control)
        )
      );
      formGroupDefinition.formControl.setValidators(formGroupDefinition.validation ?? null);
    });

    const group = this._formBuilder.group(childGroups);
    this.controls.forEach((control) => group.addControl(requireFieldName(control), this.createControl(control)));
    return group;
  }

  createControl(config: FieldConfig): AbstractControl {
    if (!config.formControl) {
      const { disabled, validation, defaultValue: value } = config;
      config.formControl = this._formBuilder.control({ disabled, value }, validation);
    }
    return config.formControl;
  }

  transferBusinessObjectToForm(sourceObject: any): void {
    this.controlsFlatten.forEach((config) =>
      requireFormControl(config).setValue(businessObjectFieldValue(config, sourceObject))
    );
    this.notifier.notify();
  }

  cleanMaskAndTransferValuesToBusinessObject(targetObject: any, createProperty: boolean = false): void {
    this.controlsFlatten.forEach((fieldConfig) =>
      Helper.copyFormSingleFormConfigToBusinessObject(this.formConfig(), fieldConfig, targetObject, createProperty)
    );
  }

  setDefaultValuesAndEnableSubmit() {
    if (this.submitButton !== undefined) {
      this.submitButton.disabled = false;
    }
    this.setDefaultValues();
    this.notifier.notify();
  }

  setDefaultValues() {
    this.form.reset();
    this.controlsFlatten.forEach((config) => {
      if (config.defaultValue !== null && config.defaultValue !== undefined) {
        requireFormControl(config).setValue(config.defaultValue);
      }
    });
  }

  handleSubmit(event: Event) {
    if (this.submitButton) {
      this.submitButton.disabled = true;
    }

    event.preventDefault();
    event.stopPropagation();

    this.submitBt.emit(this.form.value);
    this.notifier.notify();
  }

  setDisableAll(disable: boolean) {
    const method = disable ? 'disable' : 'enable';
    FormHelper.flattenConfigMap(this.config()).forEach((fieldConfig) => {
      if (fieldConfig.inputType !== InputType.Pbutton) {
        requireFormControl(fieldConfig)[method]();
      }
      fieldConfig.disabled = disable;
    });
    this.notifier.notify();
  }

  setDisabled(name: string, disable: boolean) {
    if (this.form.controls[name]) {
      const method = disable ? 'disable' : 'enable';
      this.form.controls[name][method]();
    } else {
      FormHelper.getFieldConfigs(this.config()).forEach((item) => {
        if (item.field === name) {
          item.disabled = disable;
        }
      });
    }
    this.notifier.notify();
  }

  /**
   * Returns the configuration of a field or button of this form, also of one inside a field group.
   *
   * @param name - Field name
   * @returns The configuration, undefined when the form has no field of that name
   */
  fieldConfig(name: string): FieldConfig | undefined {
    return FormHelper.flattenConfigMap(this.config()).find((fieldConfig) => fieldConfig.field === name);
  }

  value(name: string): unknown {
    return this.dataFieldConfig(name)?.formControl?.value;
  }

  setValue(name: string, value: unknown): void {
    const fieldConfig = this.dataFieldConfig(name);
    if (!fieldConfig) throw new Error(`Dynamic form has no field "${name}".`);
    requireFormControl(fieldConfig).setValue(value, { emitEvent: true });
  }

  /** Color bars of an input for the buttons that need it. */
  protected needBars(fieldConfig: FieldConfig): string | null {
    return needBars(fieldConfig.field, this.visibleButtons, this);
  }

  /** What the visible buttons still need. */
  protected buttonNeedStates(): ButtonNeedState[] {
    return buttonNeedStates(this.visibleButtons, this);
  }

  isFieldActive(name: string): boolean {
    const fieldConfig = this.dataFieldConfig(name);
    return !!fieldConfig && !fieldConfig.invisible && !!fieldConfig.formControl && !fieldConfig.formControl.disabled;
  }

  /**
   * Applies the state to the FieldConfig of the button, which the reactive button components render; the
   * FieldConfig is instrumented, so the form re-renders.
   */
  setButtonState(name: string, state: FormButtonState): void {
    const button = this.fieldConfig(name);
    if (!button || !isButton(button)) {
      return;
    }
    if (state.disabled !== undefined) button.disabled = state.disabled;
    if (state.loading !== undefined) button.groupItemUseOrLoading = state.loading;
    if (state.invisible !== undefined) button.invisible = state.invisible;
    if (state.labelKey !== undefined) button.labelKey = state.labelKey;
  }

  private dataFieldConfig(name: string): FieldConfig | undefined {
    const fieldConfig = this.fieldConfig(name);
    return fieldConfig && !isButton(fieldConfig) ? fieldConfig : undefined;
  }

  hasFieldset(): boolean {
    const fieldConfigs: FieldConfig[] = this.controls;
    return fieldConfigs.length > 0 && !!fieldConfigs[0].fieldsetName;
  }

  createFieldsetConfigs(): FieldsetConfig[] {
    const fieldsetConfigs: FieldsetConfig[] = [];
    const fieldConfigs: FieldConfig[] = this.controls;
    let oldFieldsetName: string | undefined;
    let fieldsetConfig: FieldsetConfig | undefined;
    fieldConfigs.forEach((fieldConfig) => {
      if (!fieldsetConfig || fieldConfig.fieldsetName !== oldFieldsetName) {
        fieldsetConfig = new FieldsetConfig(fieldConfig.fieldsetName);
        fieldsetConfigs.push(fieldsetConfig);
        oldFieldsetName = fieldConfig.fieldsetName;
      }
      fieldsetConfig.fieldConfig.push(fieldConfig);
    });
    return fieldsetConfigs;
  }

  helpLink(event: unknown): void {
    this.formConfig().helpLinkFN?.();
  }
}

function isButton(fieldConfig: FieldConfig): boolean {
  return fieldConfig.inputType === InputType.Pbutton;
}

class FieldsetConfig {
  fieldConfig: FieldConfig[] = [];

  constructor(public fieldsetName: string | undefined) {}
}
