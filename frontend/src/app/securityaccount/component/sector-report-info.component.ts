import { Component, input } from '@angular/core';
import type { SectorAffected, SectorReportInfo } from '../../entities/view/sector.report.info';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';

/** One warning of the classification: the number of positions it affects and their value. */
interface SectorWarning {
  key: 'undatedOrStale' | 'unconfirmed' | 'needsConfirmation' | 'recomputePending';
  count: ColumnConfig;
  amount: ColumnConfig;
}

/**
 * The figures below a sector report: the as-of range of the sector profiles used, the positions affected by each
 * warning of the classification, the positions without a price on the valuation date and, for a past date, the note
 * of the server that today's classification was used. A warning that affects no position is not shown.
 */
@Component({
  selector: 'sector-report-info',
  template: `
    @let data = info();
    <div class="d-flex flex-wrap gap-4 mt-2">
      @for (dateField of dateFields; track dateField.field) {
        @if (getValueByPath(data, dateField); as date) {
          <span>
            <strong>{{ dateField.headerTranslated }}:</strong>
            {{ date }}
          </span>
        }
      }
      @for (warning of warnings; track warning.key) {
        @if (affected(data, warning).count > 0) {
          <span>
            <strong>{{ warning.count.headerTranslated }}:</strong>
            {{ getValueByPath(data, warning.count) }} ({{ getValueByPath(data, warning.amount) }})
          </span>
        }
      }
      @if (data.priceMissing.count > 0) {
        <span>
          <strong>{{ priceMissingField.headerTranslated }}:</strong>
          {{ data.priceMissing.names.join(', ') }}
        </span>
      }
    </div>
    @if (data.historyNote) {
      <p class="fst-italic mt-1">{{ data.historyNote }}</p>
    }
  `
})
export class SectorReportInfoComponent extends ShowRecordConfigBase {
  /** The sector fields of a report response. */
  readonly info = input.required<SectorReportInfo>();

  readonly dateFields: ColumnConfig[];
  readonly warnings: SectorWarning[];
  readonly priceMissingField: ColumnConfig;

  constructor() {
    super();
    this.dateFields = [
      this.addColumn(DataType.DateString, 'asOfFrom', 'SECTOR_AS_OF_FROM', true, false),
      this.addColumn(DataType.DateString, 'asOfTo', 'SECTOR_AS_OF_TO', true, false)
    ];
    this.warnings = [
      this.warning('undatedOrStale', 'SECTOR_UNDATED_OR_STALE'),
      this.warning('unconfirmed', 'REPLICATION_UNCONFIRMED'),
      this.warning('needsConfirmation', 'SECTOR_NEEDS_CONFIRMATION'),
      this.warning('recomputePending', 'SECTOR_RECOMPUTE_PENDING')
    ];
    this.priceMissingField = this.addColumn(DataType.String, 'priceMissing.names', 'SECTOR_PRICE_MISSING', true, false);
    this.translateHeadersAndColumns();
  }

  affected(data: SectorReportInfo, warning: SectorWarning): SectorAffected {
    return data[warning.key];
  }

  private warning(key: SectorWarning['key'], headerKey: string): SectorWarning {
    return {
      key,
      count: this.addColumn(DataType.NumericInteger, key + '.count', headerKey, true, false),
      amount: this.addColumn(DataType.Numeric, key + '.amount', headerKey, true, false)
    };
  }
}
