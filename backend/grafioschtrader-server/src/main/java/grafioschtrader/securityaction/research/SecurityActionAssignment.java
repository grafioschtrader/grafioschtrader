package grafioschtrader.securityaction.research;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.springframework.ai.chat.prompt.Prompt;

import grafioschtrader.dto.SecurityActionResearch;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.research.ResearchAssignment;
import grafioschtrader.research.ResearchMaterial;
import grafioschtrader.research.ResearchRequest;
import grafioschtrader.research.SecurityIdentifiers;
import grafioschtrader.research.SourceDocument;
import grafioschtrader.research.WebResearchRun;
import grafioschtrader.securityaction.research.ResearchAnswer.Result;
import grafioschtrader.securityaction.research.ResearchAnswer.SearchTerm;
import grafioschtrader.securityaction.research.ResearchStepVerifier.Verified;
import grafioschtrader.securityaction.research.SecurityActionAssignment.Finding;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.AIRequestPurpose;
import grafioschtrader.types.SecurityActionResearchOutcome;

/**
 * The research of a case of the work list: it looks for the steps that lead from an instrument to its present
 * identifier.
 *
 * @param researched the case as it was at the start of the run
 * @param verifier   checks the claimed steps
 * @param unchanged  tells whether the case is still the one the run has started for
 */
record SecurityActionAssignment(Case researched, ResearchStepVerifier verifier, BooleanSupplier unchanged)
    implements ResearchAssignment<ResearchAnswer, Finding> {

  static final String FAILED_CHANGED = "gt.security.action.research.changed";

  /** A case with its reported ISIN, null without one, and the recorded actions of the instrument. */
  record Case(Integer idHint, Security security, String isinTarget, List<SecurityActionStep> recorded) {
  }

  /** What a run has found. */
  record Finding(List<SecurityActionStep> steps, SecurityActionResearch research) {
  }

  @Override
  public Security security() {
    return researched.security();
  }

  @Override
  public String label() {
    return "case " + researched.idHint();
  }

  @Override
  public AIRequestPurpose purpose() {
    return AIRequestPurpose.RESEARCH_SECURITY_ACTION;
  }

  @Override
  public boolean isUnchanged() {
    return unchanged.getAsBoolean();
  }

  @Override
  public String changedKey() {
    return FAILED_CHANGED;
  }

  /** The identifiers of the case; its two ISINs with their CUSIPs, ticker and name. */
  @Override
  public String firstQuery() {
    List<String> terms = new ArrayList<>(WebResearchRun.isinTerms(security().getIsin()));
    terms.addAll(WebResearchRun.isinTerms(researched.isinTarget()));
    WebResearchRun.addText(terms, security().getTickerSymbol());
    WebResearchRun.addText(terms, security().getName());
    return String.join(" ", terms);
  }

  @Override
  public Collection<String> knownIsins() {
    Set<String> isins = new LinkedHashSet<>();
    isins.add(security().getIsin());
    isins.add(researched.isinTarget());
    isins.addAll(recordedTargets(researched.recorded()));
    isins.remove(null);
    return isins;
  }

  /**
   * The ISINs the recorded actions of an instrument lead to.
   *
   * @param recorded the recorded actions
   * @return the ISINs, without null
   */
  static Set<String> recordedTargets(List<SecurityActionStep> recorded) {
    Set<String> isins = new LinkedHashSet<>();
    recorded.forEach(step -> {
      isins.add(step.isinNew());
      step.allotments().forEach(allotment -> isins.add(allotment.isinNew()));
    });
    isins.remove(null);
    return isins;
  }

  @Override
  public String eventText(String event) {
    return SearchTerm.textOf(event).orElse(SearchTerm.ISIN_CHANGE.text());
  }

  @Override
  public Set<String> lineTerms() {
    Set<String> terms = new LinkedHashSet<>();
    terms.add(security().getTickerSymbol());
    terms.add(security().getName());
    addIsinTerms(terms, security().getIsin());
    addIsinTerms(terms, researched.isinTarget());
    researched.recorded().forEach(step -> addIsinTerms(terms, step.isinNew()));
    terms.remove(null);
    return terms;
  }

  private static void addIsinTerms(Set<String> terms, String isin) {
    if (isin != null) {
      terms.add(isin);
      terms.add(SecurityIdentifiers.nationalOf(isin));
    }
  }

  @Override
  public Prompt prompt(ResearchMaterial material, boolean lastRound) {
    return ResearchPrompt.build(researched, material, lastRound);
  }

  @Override
  public Class<ResearchAnswer> answerType() {
    return ResearchAnswer.class;
  }

  @Override
  public ResearchRequest requestOf(ResearchAnswer answer) {
    return answer.request();
  }

  @Override
  public Optional<Finding> finding(ResearchAnswer answer, Map<String, SourceDocument> documents, String model) {
    return answer.result() == null ? Optional.empty() : Optional.of(finding(answer.result(), documents, model));
  }

  private Finding finding(Result result, Map<String, SourceDocument> documents, String model) {
    List<ResearchAnswer.StepClaim> claims = result.steps() == null ? List.of() : result.steps();
    Verified verified = verifier.verify(security(), researched.isinTarget(), claims, documents);
    SecurityActionResearchOutcome outcome = !verified.steps().isEmpty() ? SecurityActionResearchOutcome.ACTIONS
        : claims.isEmpty() && SecurityActionResearchOutcome.NO_ACTION.name().equals(result.outcome())
            ? SecurityActionResearchOutcome.NO_ACTION
            : SecurityActionResearchOutcome.UNCLEAR;
    return new Finding(verified.steps(),
        new SecurityActionResearch(outcome, SecurityActionHintService.now().withNano(0), model,
            documents.values().stream().map(SourceDocument::url).distinct().toList(), verified.dropped(),
            WebResearchRun.openPoints(result.openPoints())));
  }
}
