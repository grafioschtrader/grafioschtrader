import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { computed, DestroyRef, inject, Directive, signal, output, input } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import moment from 'moment';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { Security } from '../../entities/security';
import { plainToInstance } from 'class-transformer';
import { DeleteCreateMultiple } from '../../securitycurrency/service/delete.create.multiple';
import { ClassConstructor } from 'class-transformer/types/interfaces';
import { BaseSettings } from '../../lib/base.settings';

@Directive()
export abstract class SplitPeriodTableBase<T> extends TableConfigBase {
  private messageToastService: MessageToastService = inject(MessageToastService);

  protected readonly destroyRef = inject(DestroyRef);

  readonly maxRows = input.required<number>();
  readonly editData = output<any>();
  readonly savedData = output<any>();

  readonly selectedRow = signal<T | null>(null);
  dataChanged = false;
  readonly dataList = signal<T[]>([]);
  /** The rows as they were read from the server; sent along on saving, so that it notices a change made meanwhile. */
  private storedList: T[] = [];
  /** A new columns reference also updates the projected templates of the OnPush table. */
  readonly tableFields = computed(() => {
    this.fieldsRevision();
    return [...this.fields];
  });

  protected constructor(
    public dataSortKey: keyof T & string,
    public maxRowMessageKey: string,
    private classz: ClassConstructor<T>,
    private deleteCreateMultipleService: DeleteCreateMultiple<T>
  ) {
    super();
    this.multiSortMeta.push({ field: dataSortKey, order: 1 });
  }

  /**
   * Shows the rows to edit.
   *
   * @param securitysplitList - The rows to show, the stored ones or those of a proposed change
   * @param dataChanged - Whether the rows differ from the stored ones
   * @param storedList - The rows stored on the server, by default the rows shown
   */
  setDataList(securitysplitList: T[], dataChanged: boolean, storedList: T[] = securitysplitList) {
    this.dataChanged = dataChanged;
    this.storedList = [...storedList];
    this.selectedRow.set(null);
    this.dataList.set([...securitysplitList]);
    this.createTranslatedValueStoreAndFilterField(this.dataList());
  }

  public addDataRow(rowData: T): void {
    const dateStr = moment(rowData[this.dataSortKey] as moment.MomentInput).format(
      BaseSettings.FORMAT_DATE_SHORT_NATIVE
    );
    const rows = this.dataList();
    const replacePos = rows.findIndex(
      (ss) =>
        ss[this.dataSortKey] === dateStr ||
        moment(ss[this.dataSortKey] as moment.MomentInput).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE) === dateStr
    );

    if (replacePos === -1) {
      if (rows.length < this.maxRows()) {
        this.dataList.set([...rows, rowData]);
      } else {
        this.messageToastService.showMessageI18n(InfoLevelType.ERROR, 'SECURITY_SPLITS_MAX_REACHED', {
          maxSplits: this.maxRows()
        });
        return;
      }
    } else {
      this.dataList.set(rows.map((row, index) => (index === replacePos ? rowData : row)));
      if (this.selectedRow() === rows[replacePos]) {
        this.selectedRow.set(rowData);
      }
    }

    this.dataChanged = true;
    this.createTranslatedValueStoreAndFilterField(this.dataList());
  }

  onClickDelete() {
    this.dataList.update((rows) => rows.filter((row) => row !== this.selectedRow()));
    this.selectedRow.set(null);
    this.dataChanged = true;
  }

  onClickEdit() {
    const selected = this.selectedRow();
    if (selected) this.editData.emit(selected);
  }

  createEntity(type: new () => T, item?: any): T {
    return new type();
  }

  save(security: Security, noteRequest: string): void {
    const id = security.idSecuritycurrency;
    if (id == null) return;
    if (this.dataChanged) {
      this.deleteCreateMultipleService
        .deleteAndCreateMultiple(id, this.cleaned(this.dataList()), noteRequest, this.cleaned(this.storedList))
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((savedEntity) => {
          this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'MSG_RECORD_SAVED', {
            i18nRecord: 'SECURITY_SPLITS'
          });
          this.savedData.emit(new SaveSecuritySuccess(security, true));
        });
    } else {
      this.savedData.emit(new SaveSecuritySuccess(security, true));
    }
    this.savedData.emit(new SaveSecuritySuccess(security, false));
  }

  /** Copies the rows without the fields added for the table. */
  private cleaned(rows: T[]): T[] {
    return plainToInstance(this.classz, rows, <any>{ excludeExtraneousValues: true });
  }
}

export class SaveSecuritySuccess {
  constructor(
    public security: Security,
    public success: boolean
  ) {}
}
