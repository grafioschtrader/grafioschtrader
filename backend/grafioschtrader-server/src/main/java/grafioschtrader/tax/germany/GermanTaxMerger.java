package grafioschtrader.tax.germany;

import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.types.MergerTaxTreatmentDe;

/**
 * What the German tax help needs of one applied merger. The sale of the old security and the purchase of the successor
 * carry the application id, by which the engine finds this record.
 *
 * @param treatment    the German tax treatment, null for a merger in cash only
 * @param cashAmount   the cash per old unit in the currency of the old security, null without cash part
 * @param hasSuccessor whether the merger delivers successor units
 */
record GermanTaxMerger(MergerTaxTreatmentDe treatment, Double cashAmount, boolean hasSuccessor) {

  /**
   * Derives the record of an application of a merger.
   *
   * @param application the tenant's application of the merger
   * @return the treatment and cash amount
   */
  static GermanTaxMerger of(SecurityActionApplication application) {
    final SecurityAction action = application.getSecurityAction();
    return new GermanTaxMerger(action.getMergerTaxTreatmentDe(), action.getCashAmount(),
        action.getSecurityNew() != null);
  }

  /** Whether the lots of the old shares continue in the successor, also when the treatment is undetermined. */
  boolean swapsShares() {
    return hasSuccessor && (treatment == null || treatment.swapsShares());
  }
}
