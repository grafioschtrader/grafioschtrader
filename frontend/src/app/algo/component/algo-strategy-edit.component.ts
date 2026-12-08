import { requireInitialized } from '../../lib/helper/required-state';
import { requireFormControl } from '../../lib/dynamic-form/models/form-control-access';
import { Subscription } from 'rxjs';
import {
  afterNextRender,
  inject,
  Injector,
  DestroyRef,
  signal,
  Component,
  OnInit,
  viewChild,
  input
} from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { SimpleEntityEditBase } from '../../lib/edit/simple.entity.edit.base';
import { requireAlgoNodeId } from '../model/algo.top.asset.security';
import { AlgoStrategy } from '../model/algo.strategy';
import { TranslateModule } from '@ngx-translate/core';
import { HelpIds } from '../../lib/help/help.ids';
import { AlgoStrategyService } from '../service/algo.strategy.service';
import { AppHelper } from '../../lib/helper/app.helper';
import { AlgoCallParam, AlgoStrategyDefinitionForm } from '../model/algo.dialog.visible';
import { AlgoStrategyImplementationType } from '../../shared/types/algo.strategy.implementation.type';
import {
  ClassDescriptorInputAndShow,
  FieldDescriptorInputAndShow
} from '../../lib/dynamicfield/field.descriptor.input.and.show';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { FieldConfig } from '../../lib/dynamic-form/models/field.config';
import { BaseParam } from '../../lib/entities/base.param';
import { AppSettings } from '../../shared/app.settings';
import { SelectOptionsHelper } from '../../lib/helper/select.options.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { AlgoStrategyHelper } from './algo.strategy.helper';
import { DynamicFieldModelHelper } from '../../lib/helper/dynamic.field.model.helper';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { DynamicFormComponent } from '../../lib/dynamic-form/containers/dynamic-form/dynamic-form.component';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { YamlEditorComponent } from './yaml-editor.component';
import { ButtonModule } from '@openng/optimus-ui/button';
import * as yaml from 'js-yaml';
import { FormHelper } from '../../lib/dynamic-form/components/FormHelper';
import { Helper } from '../../lib/helper/helper';

/** Default YAML template for the Mean Reversion Dip strategy */
const STRATEGY_TEMPLATE_YAML = `strategy_name: daily_dip_with_stop
universe:
  direction: long_only
cooldowns:
  after_buy_days: 2
  after_sell_days: 2
  max_trades_per_asset_per_30d: 10
entry:
  lookback_T: 10
  dip_reference:
    type: price_T_ago
  dip_threshold_pct: -0.12
  initial_buy_sizing:
    mode: pct_portfolio
    pct: 0.03
profit_management:
  # Partial profit taking. Switch scale_out_enabled on to give the position back in the tranches below;
  # each of them executes at most once per position, and the last one closes whatever is left.
  scale_out_enabled: false
  sell_fraction_basis: current_position
  scale_out_plan:
    - id: t1
      trigger:
        type: pct_gain
        value: 0.04
        reference: avg_cost
      sell_fraction: 0.33
    - id: t2
      trigger:
        type: pct_gain
        value: 0.07
        reference: avg_cost
      sell_remainder: true
  take_profit:
    mode: pct_gain
    pct: 0.10
    reference: avg_cost
downside_management:
  # Additional loss rule. A hard stop does not need it; indicator confirmation and averaging down do.
  trigger:
    down_reference: avg_cost
    down_threshold_pct: -0.10
    decision_basis: simple_threshold
  # The loss action alone selects the variant: A_sell_loss sells at the stop, B_average_down buys more instead.
  loss_action: A_sell_loss
  variant_A_sell_loss:
    stop_type: hard_stop
    stop_reference: avg_cost
    stop_threshold_pct: -0.10
  variant_B_average_down:
    add_sizing:
      mode: pct_portfolio
      pct: 0.01
    max_adds: 3
    add_step_rule:
      type: each_n_pct_drop
      reference: initial_entry_price
      drop_pct_step: 0.05
risk_controls:
  max_position_exposure_pct: 0.10
  max_position_drawdown_pct: 0.25
  force_exit_on_risk_breach: true
`;

/**
 * Allows editing a new or existing strategy. The input fields will be different according to the selected strategy.
 * For simple strategies, input fields are created dynamically from FieldDescriptorInputAndShow definitions.
 * For complex strategies (e.g. AS_OBSERVED_SECURITY_MEAN_REVERSION_DIP), a Monaco YAML editor is shown to edit the nested JSON config
 * with syntax highlighting, autocompletion, validation, and hover documentation.
 */
@Component({
  selector: 'algo-strategy-edit',
  template: ` <p-dialog
    styleClass="big-dialog"
    header="{{ 'ALGO_STRATEGY' | translate }}"
    [visible]="visibleDialog()"
    [style]="{ width: dialogWidth() }"
    (onShow)="onShow($event)"
    (onHide)="onHide($event)"
    [modal]="true">
    @if (isExposureSignal()) {
      <label for="exposure-preset">{{ 'EXPOSURE_PRESET' | translate }}</label>
      <select id="exposure-preset" class="form-select mb-2" (change)="applyExposurePreset($event)">
        <option value="">{{ 'EXPOSURE_PRESET_SELECT' | translate }}</option>
        @for (key of exposurePresetKeys(); track key) {
          <option [value]="key">{{ key | translate }}</option>
        }
      </select>
    }
    <dynamic-form
      [config]="config"
      [formConfig]="formConfig"
      [translateService]="translateService"
      #form="dynamicForm"
      (submitBt)="submit($event)" />

    @if (isComplexStrategy()) {
      <yaml-editor
        #yamlEditor
        format="STRATEGY"
        [activatable]="configObject.activatable.formControl?.value !== false"
        [(value)]="yamlContent"
        [height]="'500px'"
        [schema]="configObject.activatable.formControl?.value === false ? draftYamlSchema() : yamlSchema()" />
      <div class="mt-2 text-end">
        <p-button [label]="'LOAD_TEMPLATE' | translate" severity="secondary" (click)="loadTemplate()" styleClass="me-2">
          <i class="pi pi-file" pButtonIcon></i>
        </p-button>
        <p-button
          [label]="'APPLY' | translate"
          [disabled]="yamlEditor.validating || !yamlEditor.syntaxValid"
          (click)="submitComplexStrategy()">
          <i class="pi pi-check" pButtonIcon></i>
        </p-button>
      </div>
    }
  </p-dialog>`,
  imports: [TranslateModule, DialogModule, DynamicFormComponent, YamlEditorComponent, ButtonModule]
})
export class AlgoStrategyEditComponent extends SimpleEntityEditBase<AlgoStrategy> implements OnInit {
  private algoStrategyService: AlgoStrategyService = inject(AlgoStrategyService);

  private readonly pendingReads = new Map<string, Subscription>();
  private readonly cleanupReads = inject(DestroyRef).onDestroy(() =>
    this.pendingReads.forEach((request) => request.unsubscribe())
  );
  private replaceAlgoRequest(key: string): Subscription {
    this.pendingReads.get(key)?.unsubscribe();
    const request = new Subscription();
    this.pendingReads.set(key, request);
    return request;
  }

  private readonly injector = inject(Injector);
  private readonly http = inject(HttpClient);
  private formRender?: ReturnType<typeof afterNextRender>;
  readonly yamlEditor = viewChild(YamlEditorComponent);
  readonly algoCallParam = input.required<AlgoCallParam>();

  private getStrategyDefinitionForm(): AlgoStrategyDefinitionForm {
    const definition = this.algoCallParam().algoStrategyDefinitionForm;
    if (!definition) throw new Error('Algo strategy editing requires its strategy form definitions.');
    return definition;
  }

  dynamicModel: any = {};
  algoStrategyImplementationsChangedSub?: Subscription;
  ignoreValueChanged = false;
  readonly isComplexStrategy = signal(false);
  readonly isExposureSignal = signal(false);
  /** The selected type is one of the alert types, which can notify once. */
  readonly isAlertType = signal(false);
  readonly exposurePresetKeys = signal<string[]>([]);
  private exposurePresets: Record<string, Record<string, string | number>> = {};

  /** A template changes only the expression and sizing fields supplied by the backend. */
  applyExposurePreset(event: Event): void {
    const key = (event.target as HTMLSelectElement).value;
    const values = this.exposurePresets[key];
    if (!values) return;
    Object.entries(values).forEach(([field, value]) => {
      const config = this.configObject[field];
      if (config) {
        const control = requireFormControl(config);
        control.setValue(value);
        control.markAsDirty();
      }
    });
  }

  get fieldDescriptorInputAndShows(): FieldDescriptorInputAndShow[] {
    return this.formDefinition.fieldDescriptorInputAndShows;
  }

  /** Fields and cross-field constraints of the selected simple strategy on the level of the edited node. */
  private initializedFormDefinition?: ClassDescriptorInputAndShow;

  private get formDefinition(): ClassDescriptorInputAndShow {
    return requireInitialized(this.initializedFormDefinition, 'AlgoStrategyEditComponent.formDefinition');
  }

  private set formDefinition(value: ClassDescriptorInputAndShow) {
    this.initializedFormDefinition = value;
  }

  readonly dialogWidth = signal('700px');

  /** YAML content for complex strategies, bound to the Monaco editor */
  readonly yamlContent = signal('');

  /** JSON Schema for the Mean Reversion Dip strategy, loaded from assets */
  readonly yamlSchema = signal<any>(undefined);
  readonly draftYamlSchema = signal<any>(undefined);

  private static readonly FIELD_STRATEGY_CONFIG = 'strategyConfig';

  constructor() {
    super(HelpIds.HELP_ALGO_STRATEGY, 'ALGO_STRATEGY', inject(AlgoStrategyService));
    this.loadYamlSchema();
  }

  ngOnInit(): void {
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 6, this.helpLink.bind(this));
    this.config = [
      DynamicFieldHelper.createFieldSelectString(AlgoStrategyHelper.FIELD_STRATEGY_IMPL, 'ALGO_STRATEGY_NAME', true),
      DynamicFieldHelper.createSubmitButton()
    ];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config);
    this.viewChanged();
  }

  protected override initialize(): void {
    this.isComplexStrategy.set(false);
    this.dialogWidth.set('700px');
    this.yamlContent.set('');
    this.config = [this.config[0], this.config[this.config.length - 1]];
    this.config[this.config.length - 1].invisible = false;
    requireFormControl(this.configObject[AlgoStrategyHelper.FIELD_STRATEGY_IMPL]).enable();
    this.valueChangedOnAlgoStrategyImplementation();
    const algoCallParam = this.algoCallParam();
    if (algoCallParam.thisObject) {
      this.ignoreValueChanged = false;
      this.preparePossibleStrategies();
    } else {
      const possibleValues: AlgoStrategyImplementationType[] =
        this.getStrategyDefinitionForm().unusedAlgoStrategyMap.get(requireAlgoNodeId(algoCallParam.parentObject)) ?? [];
      this.configObject[AlgoStrategyHelper.FIELD_STRATEGY_IMPL].valueKeyHtmlOptions =
        SelectOptionsHelper.createHtmlOptionsFromEnum(
          this.translateService,
          AlgoStrategyImplementationType,
          possibleValues.map(
            (algoStrategyImplementations) => AlgoStrategyImplementationType[algoStrategyImplementations]
          ),
          false
        );
    }
  }

  /**
   * Loads the default YAML template into the Monaco editor.
   * Provides a complete example configuration as a starting point.
   */
  loadTemplate(): void {
    this.yamlContent.set(STRATEGY_TEMPLATE_YAML);
  }

  /**
   * Submits the complex strategy form by combining the selector value from the dynamic form
   * with the YAML content from the Monaco editor.
   *
   * The YAML is parsed here rather than only during the save, so that unparseable content reports itself and leaves
   * the dialog open. Letting the error escape out of the save instead left the dialog in a state the user could not
   * submit from again.
   */
  async submitComplexStrategy(): Promise<void> {
    const editor = this.yamlEditor();
    if (!editor || !(await editor.validateForSubmit())) return;
    if (this.destroyRef.destroyed || !this.visibleDialog()) return;
    if (this.yamlContent() && this.parseYaml(this.yamlContent()) === undefined) {
      return;
    }
    const value = { ...this.form().values };
    value[AlgoStrategyEditComponent.FIELD_STRATEGY_CONFIG] = this.yamlContent();
    this.submit(value);
  }

  /**
   * Parses the editor content, reporting a syntax error to the user instead of raising it.
   *
   * @param yamlStr the editor content
   * @returns the parsed object, or undefined when the content is not valid YAML
   */
  private parseYaml(yamlStr: string): any {
    try {
      return yaml.load(yamlStr);
    } catch (e) {
      this.messageToastService.showMessageI18n(InfoLevelType.ERROR, 'YAML_PARSE_ERROR');
      return undefined;
    }
  }

  private preparePossibleStrategies(): void {
    this.configObject[AlgoStrategyHelper.FIELD_STRATEGY_IMPL].valueKeyHtmlOptions =
      SelectOptionsHelper.createHtmlOptionsFromEnum(
        this.translateService,
        AlgoStrategyImplementationType,
        [
          AlgoStrategyImplementationType[
            (<AlgoStrategy>this.algoCallParam().thisObject)
              .algoStrategyImplementations as keyof typeof AlgoStrategyImplementationType
          ]
        ],
        false
      );
    const algoCallParam = this.algoCallParam();
    this.createViewFromSelectedEnum((<AlgoStrategy>algoCallParam.thisObject).algoStrategyImplementations);
    requireFormControl(this.configObject[AlgoStrategyHelper.FIELD_STRATEGY_IMPL]).setValue(
      (<AlgoStrategy>algoCallParam.thisObject).algoStrategyImplementations
    );
  }

  private valueChangedOnAlgoStrategyImplementation(): void {
    this.algoStrategyImplementationsChangedSub = requireFormControl(
      this.configObject[AlgoStrategyHelper.FIELD_STRATEGY_IMPL]
    )
      .valueChanges.pipe(this.untilDialogClosed())
      .subscribe((asi: AlgoStrategyImplementationType) => {
        if (!this.ignoreValueChanged) {
          this.createViewFromSelectedEnum(asi);
        }
      });
  }

  private createViewFromSelectedEnum(asi: string | AlgoStrategyImplementationType | null): void {
    this.isExposureSignal.set(
      asi === 'AS_EXPOSURE_SIGNAL' || asi === AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL
    );
    this.isAlertType.set(AlgoStrategy.isAlertType(asi));
    this.exposurePresets = {};
    this.exposurePresetKeys.set([]);
    const request = this.replaceAlgoRequest('strategy');
    this.formRender?.destroy();
    if (asi == null) {
      this.isComplexStrategy.set(false);
      this.yamlContent.set('');
      this.dialogWidth.set('700px');
      const submitButton = this.config[this.config.length - 1];
      submitButton.invisible = false;
      this.config = [this.config[0], submitButton];
      this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config);
      this.viewChanged();
      return;
    }
    const asiNo: number = AlgoStrategyImplementationType[asi as keyof typeof AlgoStrategyImplementationType];
    const definitions = this.getStrategyDefinitionForm();
    const inputAndShowDefinition = definitions.inputAndShowDefinitionMap.get(asiNo);
    if (!inputAndShowDefinition) {
      request.add(
        this.algoStrategyService
          .getFormDefinitionsByAlgoStrategy(asiNo)
          .pipe(this.untilDialogClosed())
          .subscribe((iasd) => {
            definitions.inputAndShowDefinitionMap.set(asiNo, iasd);
            if (iasd.isComplexStrategy) {
              this.isComplexStrategy.set(true);
              this.createComplexStrategyInput();
            } else {
              this.isComplexStrategy.set(false);
              this.setFormDefinition(
                AlgoStrategyHelper.getFormDefinitionByLevel(this.algoCallParam().parentObject, iasd)
              );
              this.strategyDefaults = iasd.defaultValues ?? {};
              this.exposurePresets = iasd.presets ?? {};
              this.exposurePresetKeys.set(Object.keys(this.exposurePresets));
              this.createDynamicInputFields();
            }
          })
      );
    } else {
      if (inputAndShowDefinition.isComplexStrategy) {
        this.isComplexStrategy.set(true);
        this.createComplexStrategyInput();
      } else {
        this.isComplexStrategy.set(false);
        this.setFormDefinition(
          AlgoStrategyHelper.getFormDefinitionByLevel(this.algoCallParam().parentObject, inputAndShowDefinition)
        );
        this.strategyDefaults = inputAndShowDefinition.defaultValues ?? {};
        this.exposurePresets = inputAndShowDefinition.presets ?? {};
        this.exposurePresetKeys.set(Object.keys(this.exposurePresets));
        this.createDynamicInputFields();
      }
    }
  }

  /**
   * Sets up the complex strategy editing view with the Monaco YAML editor.
   * The dynamic form only contains the strategy selector with a hidden submit button.
   * The actual submit is handled by a separate button below the editor.
   */
  private createComplexStrategyInput(): void {
    this.dialogWidth.set('1100px');
    const submitButton = this.config[this.config.length - 1];
    submitButton.invisible = true;
    this.config = [
      this.config[0],
      DynamicFieldHelper.createFieldCheckboxHeqF('activatable', { defaultValue: true }),
      submitButton
    ];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config);
    this.viewChanged();

    if (this.algoCallParam().thisObject) {
      this.formRender = afterNextRender(() => this.setExistingComplexModel(), { injector: this.injector });
    } else {
      this.loadTemplate();
    }
  }

  /**
   * Populates the Monaco editor with existing strategy configuration converted from JSON to YAML.
   */
  private setExistingComplexModel(): void {
    this.ignoreValueChanged = true;
    const algoStrategy = <AlgoStrategy>this.algoCallParam().thisObject;
    const model: any = {};
    model.activatable = algoStrategy.activatable;
    model[AlgoStrategyHelper.FIELD_STRATEGY_IMPL] = algoStrategy.algoStrategyImplementations;
    if (algoStrategy.strategyConfig) {
      try {
        const jsonObj = JSON.parse(algoStrategy.strategyConfig);
        this.yamlContent.set(yaml.dump(jsonObj, { lineWidth: 120, noRefs: true }));
      } catch (e) {
        this.yamlContent.set(algoStrategy.strategyConfig);
      }
    }
    this.form().transferBusinessObjectToForm(model);
    requireFormControl(this.configObject[AlgoStrategyHelper.FIELD_STRATEGY_IMPL]).disable();
    this.ignoreValueChanged = false;
  }

  private strategyDefaults: Record<string, string | number> = {};

  /**
   * Keeps the form definition of the selected strategy for the level the strategy is attached to.
   *
   * @param formDefinition the fields and cross-field constraints of that level
   */
  private setFormDefinition(formDefinition: ClassDescriptorInputAndShow): void {
    this.formDefinition = formDefinition;
  }

  /**
   * Generates the inputs of a simple strategy. The cross-field constraints of the model, such as the requirement of at
   * least one threshold, become form groups, so the form refuses what the server would reject.
   */
  private createDynamicInputFields(): void {
    this.dialogWidth.set('700px');
    const submitButton = this.config[this.config.length - 1];
    submitButton.invisible = false;
    const fieldConfig = <FieldConfig[]>(
      DynamicFieldModelHelper.createFieldsFromClassDescriptorInputAndShow(
        this.translateService,
        this.formDefinition,
        AppSettings.PREFIX_ALGO_FIELD,
        false
      )
    );

    FormHelper.flattenConfigMap(fieldConfig).forEach((field) => {
      const name = field.field;
      if (name != null && this.strategyDefaults[name] != null) field.defaultValue = this.strategyDefaults[name];
    });
    this.config = [
      this.config[0],
      ...(this.isExposureSignal()
        ? [DynamicFieldHelper.createFieldCheckboxHeqF('activatable', { defaultValue: true })]
        : []),
      // Chosen when an alert is created; afterwards it is switched in the alert overviews, which keep the baselines
      ...(this.isAlertType() && !this.algoCallParam().thisObject
        ? [DynamicFieldHelper.createFieldCheckboxHeqF('notifyOnce', { defaultValue: false })]
        : []),
      ...fieldConfig,
      submitButton
    ];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config);
    this.viewChanged();

    if (this.algoCallParam().thisObject) {
      this.formRender = afterNextRender(() => this.setExistingModel(), { injector: this.injector });
    }
  }

  private setExistingModel(): void {
    this.ignoreValueChanged = true;
    const dynamicModel = DynamicFieldModelHelper.createAndSetValuesInDynamicModel(
      (<AlgoStrategy>this.algoCallParam().thisObject)[AlgoStrategyHelper.FIELD_STRATEGY_IMPL],
      AlgoStrategyHelper.FIELD_STRATEGY_IMPL,
      (<AlgoStrategy>this.algoCallParam().thisObject).algoRuleStrategyParamMap,
      this.fieldDescriptorInputAndShows,
      true
    );
    Object.entries(this.strategyDefaults).forEach(([field, value]) => {
      if (dynamicModel[field] == null) dynamicModel[field] = value;
    });
    const existing = <AlgoStrategy>this.algoCallParam().thisObject;
    if (this.isExposureSignal() && existing.strategyConfig && !Object.keys(existing.algoRuleStrategyParamMap).length) {
      const stored: unknown = JSON.parse(existing.strategyConfig);
      if (stored && typeof stored === 'object' && !Array.isArray(stored)) {
        this.fieldDescriptorInputAndShows.forEach((field) => {
          dynamicModel[field.fieldName] = (stored as Record<string, unknown>)[field.fieldName] ?? null;
        });
      }
    }
    this.form().transferBusinessObjectToForm(dynamicModel);
    if (this.isExposureSignal()) {
      requireFormControl(this.configObject.activatable).setValue(
        (<AlgoStrategy>this.algoCallParam().thisObject).activatable
      );
    }
    requireFormControl(this.configObject[AlgoStrategyHelper.FIELD_STRATEGY_IMPL]).disable();
    this.ignoreValueChanged = false;
  }

  protected override getNewOrExistingInstanceBeforeSave(value: { [name: string]: any }): AlgoStrategy {
    const algoStrategy: AlgoStrategy = new AlgoStrategy();
    const algoCallParam = this.algoCallParam();
    if (algoCallParam.thisObject) {
      Object.assign(algoStrategy, algoCallParam.thisObject);
    }
    this.form().cleanMaskAndTransferValuesToBusinessObject(algoStrategy);
    algoStrategy.idAlgoAssetclassSecurity = requireAlgoNodeId(algoCallParam.parentObject);

    if (this.isComplexStrategy()) {
      // submitComplexStrategy has already rejected unparseable content, so this parse cannot fail on the normal path.
      const parsed = this.yamlContent() ? this.parseYaml(this.yamlContent()) : undefined;
      algoStrategy.strategyConfig = parsed === undefined ? null : JSON.stringify(parsed);
      algoStrategy.algoRuleStrategyParamMap = {};
    } else {
      algoStrategy.algoRuleStrategyParamMap = {};
      // Fields of a cross-field constraint are nested under their form group.
      const fieldValues = Helper.flattenObject(value);
      // A field left empty is not sent: the parameter table holds values only, and a missing parameter is an unset bound.
      this.fieldDescriptorInputAndShows
        .filter((fDIAS) => fieldValues[fDIAS.fieldName] != null && fieldValues[fDIAS.fieldName] !== '')
        .forEach(
          (fDIAS) =>
            (algoStrategy.algoRuleStrategyParamMap[fDIAS.fieldName] = new BaseParam(fieldValues[fDIAS.fieldName]))
        );
      if (this.isExposureSignal()) {
        const config: Record<string, unknown> = {};
        this.fieldDescriptorInputAndShows.forEach((field) => {
          const fieldValue: unknown = fieldValues[field.fieldName];
          config[field.fieldName] = fieldValue === '' || fieldValue == null ? null : fieldValue;
        });
        if (config.signalBinding === 'SIGNAL_OWN') config.idReferenceSecurity = null;
        algoStrategy.strategyConfig = JSON.stringify(config);
        algoStrategy.algoRuleStrategyParamMap = {};
      }
    }
    return algoStrategy;
  }

  override onHide(event: unknown): void {
    this.formRender?.destroy();
    this.algoStrategyImplementationsChangedSub?.unsubscribe();
    super.onHide(event);
  }

  /** Loads the JSON Schema for YAML autocompletion from the assets directory */
  private loadYamlSchema(): void {
    this.http
      .get('assets/schemas/mean-reversion-dip-draft-schema.json')
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((schema) => this.draftYamlSchema.set(schema));
    this.http
      .get('assets/schemas/mean-reversion-dip-schema.json')
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((schema) => this.yamlSchema.set(schema));
  }
}
