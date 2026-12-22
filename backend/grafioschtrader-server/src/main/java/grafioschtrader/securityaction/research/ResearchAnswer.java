package grafioschtrader.securityaction.research;

import java.util.List;

/**
 * An answer of the model, which is either a request for further sources or the result. Everything in it is a claim: the
 * server resolves the source ids, builds the search text and checks the steps against the referenced lines. Values with
 * a fixed set of names are strings here, so that an unknown one drops a step and not the whole answer.
 *
 * @param request what the model still needs, null in a result
 * @param result  the result, null in a request
 */
record ResearchAnswer(Request request, Result result) {

  /**
   * @param search a further search, null when sources are requested
   * @param read   ids of sources of the result lists
   */
  record Request(SearchRequest search, List<String> read) {
  }

  /**
   * @param identifiers ISIN, CUSIP, ticker or name, each of which occurs in the case or a source already read
   * @param event       name of a {@link SearchTerm}
   */
  record SearchRequest(List<String> identifiers, String event) {
  }

  /** Event terms a model may choose for a further search. */
  enum SearchTerm {
    REVERSE_SPLIT("reverse split old CUSIP new CUSIP"), SPLIT("share split ratio effective date"),
    ISIN_CHANGE("CUSIP ISIN change effective date"), RATIO_CHANGE("depositary receipt ratio change"),
    MERGER("merger exchange ratio cash per share effective date"),
    SPIN_OFF("spin-off distribution ratio ex-dividend date");

    private final String text;

    SearchTerm(String text) {
      this.text = text;
    }

    String text() {
      return text;
    }
  }

  /**
   * @param outcome    name of a {@link grafioschtrader.types.SecurityActionResearchOutcome}
   * @param steps      the steps, the earliest first
   * @param openPoints what stays unclear
   */
  record Result(String outcome, List<StepClaim> steps, String openPoints) {
  }

  /**
   * A step as the model claims it. For {@code oldUnits} old units the holder gets {@code newUnits} new ones.
   *
   * @param cashAmount   cash per old unit of a merger
   * @param cashCurrency its currency
   */
  record StepClaim(String event, String date, String isinOld, String isinNew, String currencyNew, Double oldUnits,
      Double newUnits, Double cashAmount, String cashCurrency, List<TargetClaim> targets, List<Reference> sources) {

    StepClaim {
      targets = targets == null ? List.of() : targets;
      sources = sources == null ? List.of() : sources;
    }
  }

  /** A target of a spin-off. */
  record TargetClaim(String isin, String currency, Double oldUnits, Double newUnits) {
  }

  /**
   * The lines of a source that prove a step, each as the first and last line number.
   *
   * @param source id of the source
   */
  record Reference(String source, List<Integer> ids, List<Integer> date, List<Integer> terms) {
  }
}
