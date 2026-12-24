package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.List;
import java.util.function.UnaryOperator;

import grafioschtrader.defect.DefectResearchDetail.TakeOver;
import grafioschtrader.dto.DefectResearchResult.Event;
import grafioschtrader.types.DefectResearchDateKind;
import grafioschtrader.types.DefectResearchEvent;
import grafioschtrader.types.DefectResearchTakeOver;

/**
 * Decides in which dialog a proved event can be taken over. A security that a tenant still needs never gets an end; it
 * becomes an instrument without price data, whose last price is carried forward.
 *
 * @param today          the current day in UTC
 * @param lastPrice      day of the newest price a connector delivered, null without one
 * @param historyDefect  whether the history connector has a defect; otherwise the security has prices
 * @param needed         whether a tenant holds the security or still receives it
 * @param openSuccession whether an open hint contains an ISIN change or a merger, whose recording settles the end
 * @param endDate        the end date for the day of an event, null when the security cannot end
 */
record DefectTakeOverRules(LocalDate today, LocalDate lastPrice, boolean historyDefect, boolean needed,
    boolean openSuccession, UnaryOperator<LocalDate> endDate) {

  /**
   * The take-over of an event.
   *
   * @param event the event
   * @param all   all proved events of the same research
   * @return the dialog with its values, {@link TakeOver#NONE} when nothing can be taken over
   */
  TakeOver of(Event event, List<Event> all) {
    if (event.event() == DefectResearchEvent.STILL_TRADED
        || event.event() != DefectResearchEvent.INSOLVENT && all.stream().anyMatch(
            other -> other.event() == DefectResearchEvent.STILL_TRADED && other.date().isAfter(event.date()))) {
      return TakeOver.NONE;
    }
    if (event.event() == DefectResearchEvent.TRADING_LINE_REMOVED) {
      return new TakeOver(DefectResearchTakeOver.EDIT, null, false, null, null);
    }
    boolean settledByAction = openSuccession
        && (event.event() == DefectResearchEvent.DELISTED || event.event() == DefectResearchEvent.LIQUIDATED);
    if (settledByAction || event.date().isAfter(today) || event.dateKind() == DefectResearchDateKind.APPROXIMATE) {
      return TakeOver.NONE;
    }
    return event.event().endsInstrument() && !needed ? end(event) : withoutPriceData(event);
  }

  private TakeOver end(Event event) {
    LocalDate end = endDate.apply(event.date());
    return end == null ? TakeOver.NONE
        : new TakeOver(DefectResearchTakeOver.ACTIVE_TO_DATE, end, end.isAfter(event.date()), null, null);
  }

  private TakeOver withoutPriceData(Event event) {
    if (!historyDefect || lastPrice == null) {
      return TakeOver.NONE;
    }
    LocalDate noTradingSince = switch (event.event()) {
    // A filing does not end the trading
    case INSOLVENT -> null;
    case SUSPENDED -> event.date();
    default -> event.dateKind() == DefectResearchDateKind.LAST_TRADING_DAY ? event.date().plusDays(1) : event.date();
    };
    return new TakeOver(DefectResearchTakeOver.NO_PRICE_DATA, null, false, noTradingSince, lastPrice.plusDays(1));
  }
}
