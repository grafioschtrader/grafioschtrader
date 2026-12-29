package grafioschtrader.defect;

import java.util.List;

/**
 * What other GTNet instances state about a defective security and could repair it, beside a connector and its end.
 *
 * @param listings    other stock exchanges with their connectors
 * @param noPrices    possible markings as without price data
 * @param frequencies other distribution frequencies
 */
record StateOptions(List<ListingOption> listings, List<NoPriceOption> noPrices, List<FrequencyOption> frequencies) {

  static final StateOptions NONE = new StateOptions(List.of(), List.of(), List.of());

  boolean isEmpty() {
    return listings.isEmpty() && noPrices.isEmpty() && frequencies.isEmpty();
  }

  /** What a caller who is no administrator may know and save, as a change request. */
  StateOptions withoutAdministration() {
    return new StateOptions(List.of(), List.of(), frequencies);
  }
}
