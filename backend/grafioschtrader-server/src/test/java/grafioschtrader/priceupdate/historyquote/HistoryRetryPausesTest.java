package grafioschtrader.priceupdate.historyquote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Security;

class HistoryRetryPausesTest {

  private static final short MAX_RETRY = 4;
  private static final LocalDate START = LocalDate.of(2026, 12, 9);
  private final HistoryRetryPauses pauses = HistoryRetryPauses.parse("6,12,20").orElseThrow();

  private void fail(Security security, LocalDate day) {
    pauses.registerFailure(security, security.getRetryHistoryLoad(), MAX_RETRY, day);
  }

  private Security failedUpToLimit() {
    Security security = new Security();
    for (int day = 0; day < MAX_RETRY; day++) {
      assertNull(security.getHistoryNextAttempt());
      fail(security, START.plusDays(day));
    }
    return security;
  }

  @Test
  @DisplayName("After the limit the attempts follow 6, 12 and 20 days apart, then none is planned any more")
  void pausesFollowOneAnother() {
    Security security = failedUpToLimit();
    assertEquals(LocalDate.of(2026, 12, 18), security.getHistoryNextAttempt());
    fail(security, security.getHistoryNextAttempt());
    assertEquals(LocalDate.of(2026, 12, 30), security.getHistoryNextAttempt());
    fail(security, security.getHistoryNextAttempt());
    assertEquals(LocalDate.of(2027, 1, 19), security.getHistoryNextAttempt());
    fail(security, security.getHistoryNextAttempt());
    assertNull(security.getHistoryNextAttempt());
    assertEquals((short) 3, security.getHistoryPauseStep());
    assertEquals(MAX_RETRY, security.getRetryHistoryLoad());
  }

  @Test
  @DisplayName("A failed manual repair during a pause does not use up the next pause")
  void failureDuringPauseKeepsThePlan() {
    Security security = failedUpToLimit();
    fail(security, LocalDate.of(2026, 12, 14));
    assertEquals(LocalDate.of(2026, 12, 18), security.getHistoryNextAttempt());
    assertEquals((short) 1, security.getHistoryPauseStep());
  }

  @Test
  @DisplayName("A new outage starts with the first pause, also when only the counter was reset")
  void newOutageStartsWithTheFirstPause() {
    Security security = failedUpToLimit();
    fail(security, LocalDate.of(2026, 12, 18));
    security.setRetryHistoryLoad((short) (MAX_RETRY - 1));
    fail(security, LocalDate.of(2026, 12, 20));
    assertEquals(LocalDate.of(2026, 12, 26), security.getHistoryNextAttempt());
  }

  @Test
  @DisplayName("0 plans no further attempt, and a malformed value is refused")
  void switchedOffAndMalformed() {
    HistoryRetryPauses off = HistoryRetryPauses.parse("0").orElseThrow();
    Security security = new Security();
    off.registerFailure(security, (short) (MAX_RETRY - 1), MAX_RETRY, START);
    assertEquals(MAX_RETRY, security.getRetryHistoryLoad());
    assertNull(security.getHistoryNextAttempt());
    for (String malformed : List.of("", "6,", "6,0,20", "6;12", "-6", "6, 12")) {
      assertTrue(HistoryRetryPauses.parse(malformed).isEmpty(), malformed);
    }
  }
}
