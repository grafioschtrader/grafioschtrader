import moment from 'moment';
import { CreateType, Securitysplit } from '../../entities/dividend.split';
import { SplitGtnetDTO } from '../../gtnet/model/gtnet-security-lookup';
import { BaseSettings } from '../../lib/base.settings';

/** Opens the security dialog on its split tab. */
export interface SplitEntry {
  /** A split to add to the stored ones, null when the user enters it. */
  split: Pick<Securitysplit, 'splitDate' | 'fromFactor' | 'toFactor'> | null;
}

const day = (row: Pick<Securitysplit, 'splitDate'>): string =>
  moment(row.splitDate).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE);

/**
 * Takes the splits of a GTNet peer into the rows of a new security. They replace those of a peer chosen before. A split
 * the user entered stays and takes precedence on its day.
 *
 * @param rows the rows of the split table, which stay unchanged
 * @param splits the splits of the peer
 * @returns the new rows; those of the peer count as read by a connector, so that a split connector can replace them
 */
export function withPeerSplits(rows: Securitysplit[], splits: SplitGtnetDTO[]): Securitysplit[] {
  const entered = rows.filter((row) => row.createType !== CreateType.CONNECTOR_CREATED);
  const enteredDays = new Set(entered.map(day));
  const taken = splits
    .filter((split) => !enteredDays.has(day(split)))
    .map(({ splitDate, fromFactor, toFactor }) =>
      Object.assign(new Securitysplit(), {
        splitDate,
        fromFactor,
        toFactor,
        createType: CreateType.CONNECTOR_CREATED,
        createModifyTime: new Date()
      })
    );
  return [...entered, ...taken];
}

/**
 * Adds a proposed split to the stored ones as if the user had entered it.
 *
 * @param stored the splits as read from the server, which stay unchanged
 * @param split the split to add; it replaces a stored one of the same day
 * @returns the rows of the split table
 */
export function withSplit(stored: Securitysplit[], split: NonNullable<SplitEntry['split']>): Securitysplit[] {
  const added = Object.assign(new Securitysplit(), {
    splitDate: split.splitDate,
    fromFactor: split.fromFactor,
    toFactor: split.toFactor,
    createType: CreateType.ADD_MODIFIED_USER,
    createModifyTime: new Date()
  });
  return [...stored.filter((row) => day(row) !== day(split)), added];
}
