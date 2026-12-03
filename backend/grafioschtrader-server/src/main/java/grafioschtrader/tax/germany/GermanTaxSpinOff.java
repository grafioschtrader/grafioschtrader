package grafioschtrader.tax.germany;

import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.types.SpinOffTaxTreatmentDe;

/**
 * What the German tax help needs of one target of an applied spin-off: how the tax treats its allotment and which share
 * of the parent's euro cost passes to the new shares.
 *
 * @param treatment  the German tax treatment recorded by the administrator
 * @param allocation the share of the parent's cost that passes to the target under German tax law: the German
 *                   allocation of the allotment when one is recorded, otherwise its economic allocation. Strictly
 *                   between 0 and 1; it matters only for a treatment that splits the cost.
 */
record GermanTaxSpinOff(SpinOffTaxTreatmentDe treatment, Double allocation) {

  /**
   * Derives the record of one allotment.
   *
   * @param allotment the allotment of the target
   * @return the treatment and allocation that apply to the German tax help
   */
  static GermanTaxSpinOff of(SecurityActionAllotment allotment) {
    final SpinOffTaxTreatmentDe treatment = allotment.getTaxTreatmentDe() == null ? SpinOffTaxTreatmentDe.UNDETERMINED
        : allotment.getTaxTreatmentDe();
    return new GermanTaxSpinOff(treatment, allotment.getEffectiveCostAllocationDe());
  }
}
