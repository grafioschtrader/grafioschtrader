import { Security } from '../../entities/security';
import type { SecurityPositionGroupSummary } from '../../entities/view/security.position.group.summary';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { TranslateService } from '@ngx-translate/core';
import type { SecurityPositionGrandSummary } from '../../entities/view/security.position.grand.summary';
import type { SecurityPositionSummary } from '../../entities/view/security.position.summary';

export abstract class SecurityaccountGroupBase<
  T extends SecurityPositionGroupSummary,
  U extends SecurityPositionGrandSummary
> {
  /**
   *
   * @param translateService Service for translation
   * @param datatableConfigBase
   * @param defaultGroup Is used as a part of the url in the service call.
   * @param defaultEntityGroup
   * @param groupedBy
   */
  protected constructor(
    protected translateService: TranslateService,
    protected datatableConfigBase: TableConfigBase,
    public defaultGroup: string,
    public defaultEntityGroup: string,
    public groupedBy: string
  ) {}

  /**
   * Add some columns to the base definition
   *
   * @param {ColumnConfig[]} internalColumnConfigs
   */
  public abstract extendColumns(internalColumnConfigs: ColumnConfig[]): void;

  /**
   * Position right after the gain or loss in the currency of the security, where a grouping inserts its risk and
   * leverage columns. Derived from the columns rather than fixed, so columns added in front of it do not shift them.
   *
   * @returns Index for the first inserted column
   */
  protected getRiskColumnIndex(): number {
    return this.datatableConfigBase.fields.findIndex((field) => field.field === 'gainLossSecurity') + 1;
  }

  public abstract getGroupValue(security: Security): string | number | null | undefined;

  /**
   * Group key of one row of the flat list. A grouping that is a property of the instrument derives it from the
   * security; a grouping the server computes per position, such as the dominant sector, overrides this.
   *
   * @param summary - Position whose group key is requested
   * @returns The key under which the group row of this position is stored
   */
  public getGroupValueOfPosition(summary: SecurityPositionSummary): string | number | null | undefined {
    return this.getGroupValue(summary.security);
  }

  public abstract translateGroupValues(securityPositionGroupSummary: T[]): void;

  public abstract getGroupValueFromGroupRow(securityPositionGroupSummary: T): any;

  public abstract getGroupRowFieldText(columnConfig: ColumnConfig, arrIndex: number, data: any, mapKey: any): string;

  public abstract getGroupRowFieldTextByRowIndex(
    columnConfig: ColumnConfig,
    arrIndex: number,
    data: any,
    rowIndex: number
  ): string;

  public abstract getChartDefinition(title: string, securityPositionGrandSummary: U): any;
}
