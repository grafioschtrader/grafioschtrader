package grafioschtrader.tax.germany;

import java.util.LinkedHashMap;
import java.util.Map;

import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.SecurityActionApplication;

/**
 * What the German tax help needs of one applied spin-off: the treatment and allocation of each of its targets. The
 * bookings of the spin-off carry the application id, by which the engine finds this record, and a child booking finds
 * its target by its security.
 *
 * @param targets the record of each target, by the id of the target security
 */
record GermanTaxSpinOffGroup(Map<Integer, GermanTaxSpinOff> targets) {

  /**
   * Derives the record of an application of a spin-off.
   *
   * @param application the tenant's application of the spin-off action
   * @return the treatment and allocation of every target
   */
  static GermanTaxSpinOffGroup of(SecurityActionApplication application) {
    final Map<Integer, GermanTaxSpinOff> targets = new LinkedHashMap<>();
    for (SecurityActionAllotment allotment : application.getSecurityAction().getAllotments()) {
      targets.put(allotment.getIdSecurityNew(), GermanTaxSpinOff.of(allotment));
    }
    return new GermanTaxSpinOffGroup(targets);
  }
}
