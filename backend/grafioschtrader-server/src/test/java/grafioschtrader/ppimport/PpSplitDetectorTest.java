package grafioschtrader.ppimport;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.dto.PpAnalysisResult.Ratio;
import grafioschtrader.dto.PpAnalysisResult.SplitFinding;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.ppimport.PpClientData.PpBooking;
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;
import grafioschtrader.types.PpSplitBasis;

@DisplayName("Share basis inferred from adjusted GT prices")
class PpSplitDetectorTest {
  private final LocalDate date = LocalDate.of(2022, 5, 9);

  @Test
  @DisplayName("Adjusted close within ten days and no default on tie")
  void adjustedCloseWithinTenDaysAndNoDefaultOnTie() {
    assertEquals(new SplitFinding(1, 0, 0, PpSplitBasis.ORIGINAL), detect(2, 1, 10, List.of(trade(200))));
    assertEquals(new SplitFinding(1, 2, 0, PpSplitBasis.ADJUSTED),
        detect(2, 1, 0, List.of(trade(200), trade(100), trade(98))));
    assertEquals(new SplitFinding(1, 1, 0, null), detect(2, 1, 0, List.of(trade(200), trade(100))));
    assertEquals(new SplitFinding(0, 0, 1, null), detect(6, 5, 0, List.of(trade(110))));
    assertEquals(new SplitFinding(0, 0, 1, null), detect(2, 1, 11, List.of(trade(100))));
    assertEquals(new SplitFinding(0, 0, 1, null), detect(2, 1, -1, List.of(trade(100))));
  }

  @Test
  @DisplayName("Dividends do not vote on share basis")
  void dividendsDoNotVoteOnShareBasis() {
    var dividend = new PpBooking("dividend", Kind.DIVIDEND, "a", "", "", "", date.atStartOfDay(), null, "EUR", 4, 2, "",
        "s", List.of(), null);
    assertEquals(new SplitFinding(0, 0, 0, null), detect(2, 1, 0, List.of(dividend)));
    assertEquals(new SplitFinding(1, 0, 0, PpSplitBasis.ORIGINAL), detect(2, 1, 0, List.of(dividend, trade(200))));
  }

  @Test
  @DisplayName("The price comparison excludes dividends and custody transfers with a share quantity")
  void onlyTradesContributeRatios() {
    var security = new Security();
    security.setCurrency("EUR");
    var bookings = List.of(Kind.DIVIDEND, Kind.SECURITY_TRANSFER, Kind.INBOUND_DELIVERY, Kind.SALE).stream()
        .map(kind -> new PpBooking(kind.name(), kind, "a", "d", "", "", date.atStartOfDay(), null, "EUR", 200, 2, "",
            "s", List.of(), null))
        .toList();
    var ratios = new ArrayList<Ratio>();
    var closes = new TreeMap<LocalDate, Double>();
    closes.put(date, 50d);
    PpAnalysisService.inspect(security, bookings, (_, _, _) -> {
    }, ratios, closes);
    assertEquals(List.of(new Ratio("INBOUND_DELIVERY", date, 2d), new Ratio("SALE", date, 2d)), ratios);
  }

  private SplitFinding detect(int to, int from, int age, List<PpBooking> trades) {
    var split = new Securitysplit();
    split.setSplitDate(date.plusDays(1));
    split.setToFactor(to);
    split.setFromFactor(from);
    var closes = new TreeMap<LocalDate, Double>();
    closes.put(date.minusDays(age), 50d);
    return PpSplitDetector.detect(trades, "EUR", List.of(split), closes);
  }

  private PpBooking trade(double amount) {
    return new PpBooking("trade", Kind.PURCHASE, "a", "d", "", "", date.atStartOfDay(), null, "EUR", amount, 2, "", "s",
        List.of(), null);
  }
}
