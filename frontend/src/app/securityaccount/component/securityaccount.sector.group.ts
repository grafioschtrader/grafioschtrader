import { TranslateService } from '@ngx-translate/core';
import { Security } from '../../entities/security';
import type { SecurityPositionSummary } from '../../entities/view/security.position.summary';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { SecurityaccountGroupBaseDynamic } from './securityaccount.group.base.dynamic';

/**
 * Groups the positions by their dominant sector. The sector is no property of the instrument: the server derives it
 * per report from the published sector weights and writes it onto each position, together with the group key of its
 * group row. A fund without a single dominant sector is in the group "Diversified", a position without a profile in
 * "Unclassified". The split of a fund over several sectors is the separate sector allocation view.
 */
export class SecurityaccountSectorGroup extends SecurityaccountGroupBaseDynamic<string> {
  constructor(translateService: TranslateService, datatableConfigBase: TableConfigBase) {
    super(translateService, datatableConfigBase, 'sector', 'sectorGroup', 'GROUP_BY_SECTOR');
  }

  /** The instrument alone does not determine its sector group; rows are keyed by {@link getGroupValueOfPosition}. */
  public getGroupValue(_security: Security): string | null {
    return null;
  }

  public override getGroupValueOfPosition(summary: SecurityPositionSummary): string | null {
    return summary.sectorGroup ?? null;
  }

  protected getGroupFieldAsString(value: string): string {
    return value;
  }
}
