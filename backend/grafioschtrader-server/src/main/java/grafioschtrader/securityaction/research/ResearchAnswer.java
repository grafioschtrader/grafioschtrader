package grafioschtrader.securityaction.research;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import grafioschtrader.research.ResearchRequest;
import grafioschtrader.research.SourceReference;

/**
 * An answer of the model, which is either a request for further sources or the result. Everything in it is a claim: the
 * server resolves the source ids, builds the search text and checks the steps against the referenced lines. Values with
 * a fixed set of names are strings here, so that an unknown one drops a step and not the whole answer.
 *
 * @param request what the model still needs, null in a result
 * @param result  the result, null in a request
 */
public record ResearchAnswer(ResearchRequest request, Result result) {

  /** Event terms a model may choose for a further search. */
  public enum SearchTerm {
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

    /** The words of a term a model has named, empty for an unknown one. */
    public static Optional<String> textOf(String name) {
      return Arrays.stream(values()).filter(term -> term.name().equals(name)).map(SearchTerm::text).findFirst();
    }
  }

  /**
   * @param outcome    name of a {@link grafioschtrader.types.SecurityActionResearchOutcome}
   * @param steps      the steps, the earliest first
   * @param openPoints what stays unclear
   */
  public record Result(String outcome, List<StepClaim> steps, String openPoints) {
  }

  /**
   * A step as the model claims it. For {@code oldUnits} old units the holder gets {@code newUnits} new ones.
   *
   * @param successor    name of the successor of a merger, for a source that does not state its ISIN
   * @param cashAmount   cash per old unit of a merger
   * @param cashCurrency its currency
   */
  public record StepClaim(String event, String date, String isinOld, String isinNew, String successor,
      String currencyNew, Double oldUnits, Double newUnits, Double cashAmount, String cashCurrency,
      List<TargetClaim> targets, List<SourceReference> sources) {

    public StepClaim {
      targets = targets == null ? List.of() : targets;
      sources = sources == null ? List.of() : sources;
    }
  }

  /** A target of a spin-off. */
  public record TargetClaim(String isin, String currency, Double oldUnits, Double newUnits) {
  }
}
