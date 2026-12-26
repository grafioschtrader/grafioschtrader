package grafioschtrader.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.Test;

import grafioschtrader.connector.instrument.generic.CashCh;
import grafioschtrader.dto.ISecuritycurrencyIdDateCloseCreateType;
import grafioschtrader.entities.Security;
import grafioschtrader.reportviews.securitycurrency.SecuritycurrencyPosition;
import grafioschtrader.types.LastpriceOrigin;

class WatchlistReportTest {
  @Test
  void onlyANewerCloseReplacesTheFundValuation() {
    LocalDate day = LocalDate.of(2025, 2, 3);
    Security security = new Security();
    security.setIdSecuritycurrency(1);
    security.setIdConnectorIntra(CashCh.ID);
    security.setUrlIntraExtend("2340656-393-1");
    security.setSLast(100d);
    security.setIntradayTimes(day.plusDays(2).atTime(12, 0), day.atStartOfDay());
    var position = new SecuritycurrencyPosition<>(security);
    var close = mock(ISecuritycurrencyIdDateCloseCreateType.class);
    when(close.getDate()).thenReturn(day);
    when(close.getClose()).thenReturn(100d);
    WatchlistReport.applyLatestHistoryquote(Map.of(1, close), position);
    assertEquals(LastpriceOrigin.INTRADAY, position.lastpriceOrigin);
    assertNull(security.getSPrevClose());
    assertNull(security.getSChangePercentage());
    when(close.getDate()).thenReturn(day.plusDays(1));
    when(close.getClose()).thenReturn(105d);
    WatchlistReport.applyLatestHistoryquote(Map.of(1, close), position);
    assertEquals(LastpriceOrigin.HISTORY_CLOSE, position.lastpriceOrigin);
    assertEquals(105d, security.getSLast());
    assertEquals(day.plusDays(1).atStartOfDay(), security.getSTimestamp());
    assertNull(security.getSQuoteTime());
  }
}
