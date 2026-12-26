package grafioschtrader.types;

/** What prevents the next step of a case from being taken over as proposed. */
public enum SecurityActionQuestion {
  /** The sources state different terms for the same step. */
  DIFFERENT_TERMS,
  /** GT has recorded the action of this day with other terms. */
  RECORDED_DIFFERENTLY,
  /** The sources name two different successors of the same instrument. */
  DIFFERENT_SUCCESSORS,
  /** A step does not follow from the steps before it. */
  GAP,
  /** The steps lead back to an instrument they have already passed. */
  CYCLE,
  /** The steps do not lead to the ISIN the dividend or split provider reported. */
  TARGET_NOT_REACHED,
  /** The next step lacks a value the form needs. */
  TERM_MISSING,
  /** The successor of an ISIN change trades in another currency. */
  OTHER_CURRENCY,
  /** A spin-off recorded for the old instrument is dated after its ISIN change and belongs to the successor. */
  LATER_SPIN_OFF,
  /** The next step takes effect after today. */
  FUTURE_DATE,
  /** The next step is a split, but the instrument is one GT keeps no splits for. */
  SPLIT_NOT_POSSIBLE,
  /** The proposal was too large, only its first step was kept. */
  INCOMPLETE
}
