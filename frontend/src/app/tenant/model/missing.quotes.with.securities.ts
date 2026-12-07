import { Currencypair } from '../../entities/currencypair';
import { Security } from '../../entities/security';
import type { MissingPriceReasonName } from '../../shared/types/missing.price.reason';

export interface MissingQuotesWithSecurities {
  year: number;
  firstEverTradingDay: Date;
  securities: Security[];
  /**
   * Currency pairs whose exchange rate is missing on some days. A holding can only be converted into the currency of
   * the tenant when its currency pair carries a rate for the day, so such a gap invalidates a reporting day just like
   * a missing security quote does.
   */
  currencypairs: Currencypair[];
  dateSecurityMissingMap: { [key: string]: number[] };
  countIdSecurityMissingsMap: { [key: number]: number };
  /**
   * Reason per trading day and instrument for every missing price that cannot be loaded from a data provider. An
   * instrument of a day that is absent here misses a price that can still be loaded.
   */
  dateSecurityReasonMap: { [date: string]: { [idSecuritycurrency: number]: MissingPriceReasonName } };
}
