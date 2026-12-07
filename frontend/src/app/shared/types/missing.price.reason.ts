/**
 * Why a held instrument has no price on a trading day. Every reason except LOADABLE means that no data provider can
 * deliver the price; the day can only be valued after the tenant or the administrator resolves the reason.
 *
 * Corresponds to backend: grafioschtrader-common/src/main/java/grafioschtrader/types/MissingPriceReason.java
 */
export enum MissingPriceReason {
  LOADABLE = 0,
  OUTSIDE_ACTIVE_RANGE = 1,
  NO_PERIOD_PRICE = 2,
  CALENDAR_NOT_UPDATED = 3
}

/** The backend serialises the reason by its constant name. */
export type MissingPriceReasonName = keyof typeof MissingPriceReason;
