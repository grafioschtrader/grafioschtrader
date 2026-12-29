import { inject, Pipe, PipeTransform } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppHelper } from '../../lib/helper/app.helper';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { deliveredBy, eventKey, SecurityActionStep } from '../model/security-action-hint';

/** Describes a step in one line: date, event, old ISIN and what the holder receives. */
@Pipe({ name: 'stepDescription' })
export class StepDescriptionPipe implements PipeTransform {
  private readonly gps = inject(GlobalparameterService);
  private readonly translateService = inject(TranslateService);

  private readonly dateField = ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'actionDate', null);
  private readonly cashField = ShowRecordConfigBase.createColumnConfig(
    DataType.Numeric,
    'cashAmount',
    null,
    true,
    false,
    { maxFractionDigits: 6 }
  );

  transform(step: SecurityActionStep): string {
    const format = (field: typeof this.dateField): string =>
      AppHelper.getValueByPathWithField(this.gps, this.translateService, step, field, field.field);
    return (
      `${step.actionDate ? format(this.dateField) + ' ' : ''}${this.translateService.instant(eventKey(step.event))}: ` +
      `${step.isinOld} → ${deliveredBy(step, () => format(this.cashField))}`
    );
  }
}
