package grafioschtrader.defect;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import grafioschtrader.research.ResearchRequest;
import grafioschtrader.research.SourceReference;
import grafioschtrader.securityaction.research.ResearchAnswer.StepClaim;

/**
 * An answer of the model on the cause of a defect, which is either a request for further sources or the result.
 * Everything in it is a claim the server checks against the referenced lines. Values with a fixed set of names are
 * strings here, so that an unknown one drops an event and not the whole answer.
 *
 * @param request what the model still needs, null in a result
 * @param result  the result, null in a request
 */
record DefectResearchAnswer(ResearchRequest request, Result result) {

  /** Event terms a model may choose for a further search besides those of a security action. */
  enum DefectSearchTerm {
    DELISTING("delisting last trading day Delisting letzter Handelstag"),
    LIQUIDATION("fund liquidation termination last trading day Fondsauflösung Liquidation"),
    REDEMPTION("early redemption bond called vorzeitige Rückzahlung Anleihe"),
    INSOLVENCY("insolvency bankruptcy filing Insolvenzantrag"),
    SUSPENSION("trading suspended suspension Handelsaussetzung"),
    TRADING_LINE("trading line removed from trading exchange Handelslinie Einstellung Börse"), IDENTIFIER("ISIN");

    private final String text;

    DefectSearchTerm(String text) {
      this.text = text;
    }

    String text() {
      return text;
    }

    /** The words of a term a model has named, empty for an unknown one. */
    static Optional<String> textOf(String name) {
      return Arrays.stream(values()).filter(term -> term.name().equals(name)).map(DefectSearchTerm::text).findFirst();
    }
  }

  /**
   * @param events      what happened to the instrument
   * @param steps       security actions, checked like those of a missing action
   * @param openPoints  what stays unclear
   * @param explanation what the model believes has happened, shown as unproved
   */
  record Result(List<EventClaim> events, List<StepClaim> steps, String openPoints, String explanation) {

    Result {
      events = events == null ? List.of() : events;
      steps = steps == null ? List.of() : steps;
    }
  }

  /**
   * An event as the model claims it.
   *
   * @param event    name of a {@link grafioschtrader.types.DefectResearchEvent}
   * @param date     the day as YYYY-MM-DD
   * @param dateKind name of a {@link grafioschtrader.types.DefectResearchDateKind}
   * @param line     the exchange as the source names it, for an event of one trading line
   * @param place    another place where the instrument is still traded
   * @param sources  the lines that prove the event
   */
  record EventClaim(String event, String date, String dateKind, String line, String place,
      List<SourceReference> sources) {

    EventClaim {
      sources = sources == null ? List.of() : sources;
    }
  }
}
