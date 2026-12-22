import { Component, OnInit } from '@angular/core';
import { disabled, SchemaPathTree } from '@angular/forms/signals';
import { TranslateModule } from '@ngx-translate/core';

import { FieldConfig } from '../../lib/dynamic-form/models/field.config';
import { GroupItem, ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { SimpleDynamicFormBase } from '../../lib/edit/simple.dynamic.form.base';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { AppHelpIds } from '../../shared/help/help.ids';
import { DEBT_ONLY_SECTORS, EconomicSector } from '../../shared/types/economic.sector';

/** The decision a sector decision dialog asks for. */
export type SectorDecisionMode =
  'issuer' | 'replication' | 'proxy' | 'sector' | 'bondSector' | 'bondIssuer' | 'companyKey' | 'split';

/** Values of all decisions; a dialog shows only the fields of its mode. */
export interface SectorDecisionModel {
  issuerSource: string | null;
  issuerRef: string | null;
  replication: string | null;
  aggregateSource: string | null;
  idProxySecuritycurrency: number | null;
  idBondIssuer: number | null;
  newBondIssuer: string | null;
  economicSector: string | null;
  companyKey: string | null;
  manualReason: string | null;
}

/** Data passed to the dialog through the DynamicDialog configuration. */
export interface SectorDecisionData {
  mode: SectorDecisionMode;
  /** Help for the originating administration tab. The instrument panel uses its own page by default. */
  helpId?: string;
  values: Partial<SectorDecisionModel>;
  /** Options of the proxy mode, loaded by the caller. */
  proxyOptions?: ValueKeyHtmlSelectOptions[];
  bondIssuerOptions?: ValueKeyHtmlSelectOptions[];
  privateBond?: boolean;
  /** Whether sovereign and government-related debt are allowed in bondSector mode (true for FIXED_INCOME, false for CONVERTIBLE_BOND). */
  allowSovereign?: boolean;
}

const ISSUERS = ['ISHARES', 'XTRACKERS', 'SPDR', 'INVESCO', 'VANECK', 'AMUNDI', 'LANDG'];
const REPLICATIONS = ['PHYSICAL', 'SYNTHETIC', 'UNKNOWN'];
const AGGREGATE_SOURCES = ['EULERPOOL', 'YAHOO'];
const NO_SECTOR = [...DEBT_ONLY_SECTORS, 'NON_EQUITY', 'UNCLASSIFIED'];

/**
 * Small decision dialog of the sector panel and of the conflict list: issuer reference, replication method, proxy,
 * the canonical sector of an equity issue, or its company key or split, each with its reason. It only collects the
 * values and closes with them, empty selections as null; the caller sends the request and shows the panel as the
 * backend returns it.
 */
@Component({
  template: `
    @if (noProxyCandidate) {
      <div class="alert alert-warning py-1 mb-2">{{ 'SECTOR_PROXY_NO_CANDIDATE' | translate }}</div>
    }
    @if (data.mode === 'bondIssuer') {
      <p class="mb-2">
        {{ 'SECTOR_BOND_CHOICE' | translate }}
        @if (data.privateBond) {
          {{ 'SECTOR_PRIVATE_ISSUER' | translate }}
        }
      </p>
    }
    <signal-dynamic-form
      [config]="config"
      [formConfig]="formConfig"
      [values]="startValues"
      [rules]="rules"
      #form="signalDynamicForm"
      (submitBt)="submit($event)" />
  `,
  imports: [SignalDynamicFormComponent, TranslateModule]
})
export class SectorDecisionDialogComponent
  extends SimpleDynamicFormBase<SignalDynamicFormComponent<SectorDecisionModel>>
  implements OnInit
{
  protected readonly data: SectorDecisionData = this.dynamicDialogConfig.data;
  readonly startValues: Partial<SectorDecisionModel> = { ...this.data.values };
  /** An empty proxy selection would not say why it is empty: only confirmed physical funds qualify. */
  readonly noProxyCandidate = this.data.mode === 'proxy' && (this.data.proxyOptions ?? []).length === 0;

  readonly rules = (p: SchemaPathTree<SectorDecisionModel>): void => {
    if (this.data.mode === 'replication') {
      disabled(p.aggregateSource, { when: ({ valueOf }) => valueOf(p.replication) !== 'SYNTHETIC' });
    } else if (this.data.mode === 'bondIssuer') {
      disabled(p.newBondIssuer, { when: ({ valueOf }) => valueOf(p.idBondIssuer) != null });
    }
  };

  constructor() {
    super(AppHelpIds.HELP_SECTOR_PANEL);
    this.helpId = this.data.helpId ?? this.helpId;
  }

  ngOnInit(): void {
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 5, this.helpLink.bind(this));
    this.config = [...this.createFields(), DynamicFieldHelper.createSubmitButton()];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
  }

  private createFields(): FieldConfig[] {
    switch (this.data.mode) {
      case 'issuer':
        return [
          this.select('issuerSource', ISSUERS, false),
          DynamicFieldHelper.createFieldInputStringHeqF('issuerRef', 80, false)
        ];
      case 'replication':
        return [
          this.select('replication', REPLICATIONS, true),
          this.select('aggregateSource', AGGREGATE_SOURCES, false)
        ];
      case 'proxy': {
        // A searchable list: an index may have many physically replicating funds as candidates
        const proxy = DynamicFieldHelper.createFieldDropdownNumberHeqF('idProxySecuritycurrency', false, {
          filter: true
        });
        const none = this.translateService.instant('UNASSIGNED');
        proxy.groupItem = [
          new GroupItem(null, none, none, null),
          ...(this.data.proxyOptions ?? [])
            .filter((option) => option.key != null)
            .map((option) => new GroupItem(Number(option.key), option.value, option.value, null))
        ];
        return [proxy];
      }
      case 'sector':
        return [
          this.select(
            'economicSector',
            Object.keys(EconomicSector).filter((key) => isNaN(Number(key)) && !NO_SECTOR.includes(key)),
            false
          ),
          DynamicFieldHelper.createFieldTextareaInputStringHeqF('manualReason', 255, true)
        ];
      case 'bondIssuer': {
        const issuers = DynamicFieldHelper.createFieldDropdownNumberHeqF('idBondIssuer', false, { filter: true });
        const none = this.translateService.instant('UNASSIGNED');
        issuers.groupItem = [
          new GroupItem(null, none, none, null),
          ...(this.data.bondIssuerOptions ?? [])
            .filter((i) => i.key != null)
            .map((i) => new GroupItem(Number(i.key), i.value, i.value, null))
        ];
        return [issuers, DynamicFieldHelper.createFieldTextareaInputStringHeqF('newBondIssuer', 100, false)];
      }
      case 'bondSector': {
        const business = Object.keys(EconomicSector).filter((key) => isNaN(Number(key)) && !NO_SECTOR.includes(key));
        const options = [...business, ...(this.data.allowSovereign ? DEBT_ONLY_SECTORS : ['CORPORATE_UNSPECIFIED'])];
        return [
          this.select('economicSector', options, true),
          DynamicFieldHelper.createFieldTextareaInputStringHeqF('manualReason', 255, true)
        ];
      }
      case 'companyKey':
        return [
          DynamicFieldHelper.createFieldInputStringHeqF('companyKey', 20, true),
          DynamicFieldHelper.createFieldTextareaInputStringHeqF('manualReason', 255, true)
        ];
      case 'split':
        return [DynamicFieldHelper.createFieldTextareaInputStringHeqF('manualReason', 255, true)];
      default:
        return this.data.mode satisfies never;
    }
  }

  private select(fieldName: string, keys: string[], required: boolean): FieldConfig {
    const fieldConfig = DynamicFieldHelper.createFieldSelectStringHeqF(fieldName, required);
    const options = keys.map((key) => new ValueKeyHtmlSelectOptions(key, this.translateService.instant(key)));
    fieldConfig.valueKeyHtmlOptions = required ? options : [new ValueKeyHtmlSelectOptions('', ''), ...options];
    return fieldConfig;
  }

  submit(value: { [name: string]: unknown }): void {
    const result: Partial<SectorDecisionModel> = {};
    for (const [key, fieldValue] of Object.entries(value)) {
      (result as Record<string, unknown>)[key] = fieldValue === '' || fieldValue === undefined ? null : fieldValue;
    }
    this.dynamicDialogRef.close(result);
  }
}
