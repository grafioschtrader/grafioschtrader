package grafioschtrader.ppimport;

import java.time.LocalDate;
import java.util.List;
import java.util.NavigableMap;

import grafioschtrader.dto.PpAnalysisResult.SplitFinding;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.ppimport.PpClientData.PpBooking;
import grafioschtrader.types.PpSplitBasis;

/** Compares implied trade prices with adjusted closes. Overlapping bands provide no evidence. */
public final class PpSplitDetector {
  private PpSplitDetector() {
  }

  /**
   * Compare implied trade prices to adjusted closes before later splits.
   *
   * @param bookings operations for one security
   * @param currency security quote currency
   * @param splits   GT split history
   * @param closes   dated adjusted closes
   * @return votes and the proposed basis, null proposal on a tie
   */
  public static SplitFinding detect(List<PpBooking> bookings, String currency, List<Securitysplit> splits,
      NavigableMap<LocalDate, Double> closes) {
    int original = 0;
    int adjusted = 0;
    int undecided = 0;
    for (var booking : bookings) {
      LocalDate date = booking.date();
      if (!booking.hasTradePrice() || splits.stream().noneMatch(s -> s.getSplitDate().isAfter(date))) {
        continue;
      }
      double factor = Securitysplit.calcSplitFatorForFromDate(splits, date);
      var close = closes.floorEntry(date);
      if ((factor >= 0.87 && factor <= 1.15) || close == null || close.getValue() <= 0
          || date.toEpochDay() - close.getKey().toEpochDay() > 10) {
        undecided++;
        continue;
      }
      double ratio = booking.grossValue(currency) / booking.shares() / close.getValue();
      boolean asBooked = ratio >= factor * 0.85 && ratio <= factor * 1.15;
      boolean onCurrentBasis = ratio >= 0.85 && ratio <= 1.15;
      if (asBooked == onCurrentBasis) {
        undecided++;
      } else if (asBooked) {
        original++;
      } else {
        adjusted++;
      }
    }
    return new SplitFinding(original, adjusted, undecided,
        original == adjusted ? null : original > adjusted ? PpSplitBasis.ORIGINAL : PpSplitBasis.ADJUSTED);
  }
}
