package grafioschtrader.ppimport;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.entities.User;
import grafioschtrader.entities.*;
import grafioschtrader.ppimport.PpClientData.Quote;
import grafioschtrader.ppimport.PpClientData.Watch;
import grafioschtrader.types.HistoryquoteCreateType;

@DisplayName("PP watchlists and prices")
class PpWatchlistsAndPricesTest {
  private final LocalDate monday = LocalDate.of(2024, 1, 8);
  private final User user = new User();
  private final Security security = new Security();

  PpWatchlistsAndPricesTest() {
    user.setIdUser(42);
    user.setRoles(List.of());
    security.setCreatedBy(42);
    security.setStockexchange(new Stockexchange());
    security.setIdSecuritycurrency(17);
    security.setActiveFromDate(monday.minusDays(2));
    security.setActiveToDate(monday.plusDays(3));
  }

  @Test
  @DisplayName("Only editable manual securities")
  void onlyEditableManualSecurities() {
    assertTrue(PpWatchlistsAndPrices.eligible(user, security));
    security.setIdConnectorHistory("feed");
    assertFalse(PpWatchlistsAndPrices.eligible(user, security));
    security.setIdConnectorHistory(null);
    security.setIdLinkSecuritycurrency(9);
    assertFalse(PpWatchlistsAndPrices.eligible(user, security));
    security.setIdLinkSecuritycurrency(null);
    security.getStockexchange().setNoMarketValue(true);
    assertFalse(PpWatchlistsAndPrices.eligible(user, security));
    security.getStockexchange().setNoMarketValue(false);
    security.setCreatedBy(7);
    assertFalse(PpWatchlistsAndPrices.eligible(user, security));
  }

  @Test
  @DisplayName("Exclude weekends today future and outside active period")
  void excludeWeekendsTodayFutureAndOutsideActivePeriod() {
    var source = new ArrayList<Quote>();
    for (int i = -3; i <= 4; i++) {
      source.add(new Quote(monday.plusDays(i), i == 1 ? 0 : 10));
    }
    assertEquals(Map.of(monday, 10d), PpWatchlistsAndPrices.candidates(security, source, monday.plusDays(2)));
    assertEquals(3, PpWatchlistsAndPrices.candidates(security, source, monday.plusDays(5)).size());
  }

  @Test
  @DisplayName("Adjusts manual close for later split")
  void adjustsManualCloseForLaterSplit() {
    var split = new Securitysplit();
    split.setSplitDate(monday.plusDays(2));
    split.setFromFactor(1);
    split.setToFactor(2);
    var price = PpWatchlistsAndPrices.adjusted(17, monday, 100, List.of(split));
    assertEquals(monday, price.getDate());
    assertEquals(50, price.getClose());
    assertEquals(HistoryquoteCreateType.MANUAL_IMPORTED, price.getCreateType());
  }

  @Test
  @DisplayName("Skips missing members and deduplicates by security id")
  void skipsMissingMembersAndDeduplicatesBySecurityId() {
    var watch = new Watch("Example", List.of("a", "b", "missing"));
    var alias = new Security();
    alias.setIdSecuritycurrency(17);
    var warnings = new ArrayList<String>();
    var members = PpWatchlistsAndPrices.members(watch, Map.of("a", security, "b", alias), (error, source, code) -> {
      assertFalse(error);
      warnings.add(code.key() + " " + source);
    });
    assertEquals(List.of(security), members);
    assertEquals(List.of("watch.skip Example missing"), warnings);
  }
}
