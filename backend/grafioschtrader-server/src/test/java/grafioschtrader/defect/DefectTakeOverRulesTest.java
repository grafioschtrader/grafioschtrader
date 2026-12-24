package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import grafioschtrader.defect.DefectResearchDetail.TakeOver;
import grafioschtrader.dto.DefectResearchResult.Event;
import grafioschtrader.types.DefectResearchDateKind;
import grafioschtrader.types.DefectResearchEvent;
import grafioschtrader.types.DefectResearchTakeOver;

/** The dialog and its values for each event; the last price was delivered on 10 December, today is the 24th. */
class DefectTakeOverRulesTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 24);
  private static final LocalDate LAST_PRICE = LocalDate.of(2026, 12, 10);
  private static final LocalDate DAY = LocalDate.of(2026, 12, 8);

  /** The end is the later of event and last price, as long as it lies before today. */
  private static DefectTakeOverRules rules(LocalDate lastPrice, boolean historyDefect, boolean needed, boolean open) {
    return new DefectTakeOverRules(TODAY, lastPrice, historyDefect, needed, open, day -> {
      LocalDate end = lastPrice != null && lastPrice.isAfter(day) ? lastPrice : day;
      return end.isBefore(TODAY) ? end : null;
    });
  }

  private static Event event(DefectResearchEvent event, LocalDate date, DefectResearchDateKind kind) {
    return new Event(event, date, kind, null, null, List.of());
  }

  @ParameterizedTest(name = "{0}, needed {1}, {2} -> {3}")
  @CsvSource(nullValues = "-", value = { "DELISTED, false, EFFECTIVE, ACTIVE_TO_DATE, -",
      "LIQUIDATED, false, LAST_TRADING_DAY, ACTIVE_TO_DATE, -",
      "DELISTED, true, LAST_TRADING_DAY, NO_PRICE_DATA, 2026-12-09",
      "REDEEMED_EARLY, true, EFFECTIVE, NO_PRICE_DATA, 2026-12-08",
      "SUSPENDED, false, LAST_TRADING_DAY, NO_PRICE_DATA, 2026-12-08", "INSOLVENT, false, EFFECTIVE, NO_PRICE_DATA, -",
      "TRADING_LINE_REMOVED, false, APPROXIMATE, EDIT, -", "DELISTED, false, APPROXIMATE, -, -",
      "SUSPENDED, false, APPROXIMATE, -, -", "STILL_TRADED, false, EFFECTIVE, -, -" })
  @DisplayName("Dialog and first day without trading")
  void dialog(DefectResearchEvent event, boolean needed, DefectResearchDateKind kind, DefectResearchTakeOver expected,
      LocalDate noTradingSince) {
    Event claimed = event(event, DAY, kind);
    TakeOver takeOver = rules(LAST_PRICE, true, needed, false).of(claimed, List.of(claimed));
    assertThat(takeOver.kind()).isEqualTo(expected);
    assertThat(takeOver.noTradingSince()).isEqualTo(noTradingSince);
    boolean end = expected == DefectResearchTakeOver.ACTIVE_TO_DATE;
    assertThat(takeOver.activeToDate()).isEqualTo(end ? LAST_PRICE : null);
    assertThat(takeOver.afterEvent()).isEqualTo(end);
    assertThat(takeOver.noDataSince())
        .isEqualTo(expected == DefectResearchTakeOver.NO_PRICE_DATA ? LAST_PRICE.plusDays(1) : null);
  }

  @Test
  @DisplayName("Nothing is taken over from the future, without a defect of the prices or without any price")
  void notPossible() {
    Event future = event(DefectResearchEvent.DELISTED, TODAY.plusDays(1), DefectResearchDateKind.EFFECTIVE);
    Event past = event(DefectResearchEvent.DELISTED, DAY, DefectResearchDateKind.EFFECTIVE);
    assertThat(rules(LAST_PRICE, true, true, false).of(future, List.of(future))).isEqualTo(TakeOver.NONE);
    assertThat(rules(LAST_PRICE, false, true, false).of(past, List.of(past))).isEqualTo(TakeOver.NONE);
    assertThat(rules(null, true, true, false).of(past, List.of(past))).isEqualTo(TakeOver.NONE);
  }

  @Test
  @DisplayName("An open merger settles the end, and a later trade contradicts every event but an insolvency")
  void otherFindings() {
    Event delisted = event(DefectResearchEvent.DELISTED, DAY, DefectResearchDateKind.EFFECTIVE);
    Event insolvent = event(DefectResearchEvent.INSOLVENT, DAY, DefectResearchDateKind.EFFECTIVE);
    Event removed = event(DefectResearchEvent.TRADING_LINE_REMOVED, DAY, DefectResearchDateKind.EFFECTIVE);
    Event traded = event(DefectResearchEvent.STILL_TRADED, TODAY.minusDays(1), DefectResearchDateKind.EFFECTIVE);
    assertThat(rules(LAST_PRICE, true, false, true).of(delisted, List.of(delisted))).isEqualTo(TakeOver.NONE);
    List<Event> all = List.of(delisted, insolvent, removed, traded);
    DefectTakeOverRules rules = rules(LAST_PRICE, true, false, false);
    assertThat(rules.of(delisted, all)).isEqualTo(TakeOver.NONE);
    assertThat(rules.of(removed, all)).isEqualTo(TakeOver.NONE);
    assertThat(rules.of(insolvent, all).kind()).isEqualTo(DefectResearchTakeOver.NO_PRICE_DATA);
  }
}
