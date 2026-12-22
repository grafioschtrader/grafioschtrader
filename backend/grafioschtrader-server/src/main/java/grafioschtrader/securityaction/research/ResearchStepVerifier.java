package grafioschtrader.securityaction.research;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import grafioschtrader.dto.SecurityActionEvidence;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.dto.SecurityActionStep.Allotment;
import grafioschtrader.entities.Security;
import grafioschtrader.securityaction.research.ResearchAnswer.Reference;
import grafioschtrader.securityaction.research.ResearchAnswer.StepClaim;
import grafioschtrader.securityaction.research.ResearchAnswer.TargetClaim;
import grafioschtrader.service.SecurityActionStepCheck;
import grafioschtrader.types.SecurityActionStepEvent;

/**
 * Turns the steps a model claims into steps of a proposal. A step counts only if the lines the model names contain its
 * identifiers, its date and its terms; the server copies these lines as quotations. It cannot tell in which direction a
 * ratio applies or who publishes the source, which stays with the administrator.
 */
@Component
public class ResearchStepVerifier {

  static final int MAX_STEPS = 3;

  /** A ratio with decimals is stored as whole numbers, enlarged by at most this factor. */
  private static final double MAX_RATIO_SCALE = 1e8;

  private static final Pattern FRACTIONS_IN_CASH = Pattern
      .compile("(?i)fraction\\w*\\b[^\\n]{0,300}?\\b(?:cash|sold|proceeds|redeemed)\\b|cash in lieu|Barausgleich");

  private final SecurityActionStepCheck stepCheck;

  public ResearchStepVerifier(SecurityActionStepCheck stepCheck) {
    this.stepCheck = stepCheck;
  }

  /**
   * @param steps   the proved steps in the order of their dates
   * @param dropped number of claimed steps that no source proves or that do not belong to the case
   */
  record Verified(List<SecurityActionStep> steps, int dropped) {
  }

  /** What a source proves: the step with the identifiers as the source states them, and the quotations. */
  private record Proof(SecurityActionStep step, SecurityActionEvidence evidence) {
  }

  /** The units and the cash of a claim after the conversion into the notation of GT. */
  private record Terms(Integer fromFactor, Integer toFactor) {
    private static final Terms NONE = new Terms(null, null);
  }

  /** The chain so far: the instruments the case and the proved steps name, with their currency. */
  private record Chain(Security security, Map<String, String> isinByNational, Map<String, String> currencyByIsin) {

    private Chain(Security security) {
      this(security, new HashMap<>(), new HashMap<>());
      add(security.getIsin(), security.getCurrency());
    }

    private void add(String isin, String currency) {
      isinByNational.put(SecurityIdentifiers.nationalOf(isin), isin);
      currencyByIsin.put(isin, currency);
    }

    /** The currency a step starts with; a successor whose currency no source states has none. */
    private String currencyOf(String isin) {
      return currencyByIsin.containsKey(isin) ? currencyByIsin.get(isin) : security.getCurrency();
    }
  }

  /**
   * Checks the claimed steps in the order of their dates.
   *
   * @param security  the instrument of the case
   * @param target    the reported ISIN, null without one
   * @param claims    the steps of the model
   * @param documents the sources that were read, by their id
   * @return the proved steps
   */
  Verified verify(Security security, String target, List<StepClaim> claims, Map<String, SourceDocument> documents) {
    Chain chain = new Chain(security);
    List<SecurityActionStep> steps = new ArrayList<>();
    List<StepClaim> ordered = claims.stream().filter(claim -> claim != null)
        .sorted(Comparator.comparing(claim -> dateOf(claim).orElse(LocalDate.MAX))).limit(MAX_STEPS).toList();
    for (StepClaim claim : ordered) {
      verify(chain, claim, documents).ifPresent(step -> {
        steps.add(step);
        if (step.leadsToSuccessor()) {
          chain.add(step.isinNew(), step.currencyNew());
        }
      });
    }
    List<SecurityActionStep> connected = connected(steps, security.getIsin(), target);
    return new Verified(connected, claims.size() - connected.size());
  }

  /**
   * Leaves out the steps that belong to another instrument or to the time after the case. A step belongs to the case if
   * the steps before it lead from the instrument to it, or if it leads on to the reported ISIN. In the second case a
   * step before it is still missing, which the case shows as a gap until it is known.
   */
  private static List<SecurityActionStep> connected(List<SecurityActionStep> steps, String isin, String target) {
    Set<String> reached = new HashSet<>(Set.of(isin));
    Set<String> leading = new HashSet<>();
    // Each pass extends a chain by at least one step or has found all of them
    for (int pass = 0; pass < steps.size(); pass++) {
      for (SecurityActionStep step : steps) {
        if (step.leadsToSuccessor() && reached.contains(step.isinOld())) {
          reached.add(step.isinNew());
        }
        if (step.leadsToSuccessor() && (step.isinNew().equals(target) || leading.contains(step.isinNew()))) {
          leading.add(step.isinOld());
        }
      }
    }
    return steps.stream().filter(step -> reached.contains(step.isinOld()) || leading.contains(step.isinOld())).toList();
  }

  private Optional<SecurityActionStep> verify(Chain chain, StepClaim claim, Map<String, SourceDocument> documents) {
    SecurityActionStepEvent event = eventOf(claim);
    if (event == null || claim.date() != null && dateOf(claim).isEmpty()) {
      return Optional.empty();
    }
    SecurityActionStep proved = null;
    for (Reference reference : claim.sources()) {
      SourceDocument document = reference == null ? null : documents.get(reference.source());
      Optional<Proof> proof = document == null ? Optional.empty() : prove(chain, event, claim, document, reference);
      if (proof.isPresent() && stepCheck.isPlausible(proof.get().step())) {
        SecurityActionStep step = proof.get().step().withEvidence(List.of(proof.get().evidence()));
        // A second source counts only if it proves the same
        if (proved == null) {
          proved = step;
        } else if (proved.key().equals(step.key()) && proved.sameTerms(step)) {
          proved = proved.combine(step);
        }
      }
    }
    return Optional.ofNullable(proved);
  }

  /** The event as GT distinguishes it: with a new ISIN a split is an ISIN change, without one it is a split. */
  private static SecurityActionStepEvent eventOf(StepClaim claim) {
    SecurityActionStepEvent event;
    try {
      event = SecurityActionStepEvent.valueOf(String.valueOf(claim.event()));
    } catch (IllegalArgumentException _) {
      return null;
    }
    if (event == SecurityActionStepEvent.NAME_CHANGE) {
      return null;
    }
    if (event == SecurityActionStepEvent.ISIN_CHANGE || event.isSplit()) {
      Optional<String> target = SecurityIdentifiers.nationalOfStated(claim.isinNew());
      boolean keepsIsin = target.isEmpty() || target.equals(SecurityIdentifiers.nationalOfStated(claim.isinOld()));
      if (!keepsIsin) {
        return SecurityActionStepEvent.ISIN_CHANGE;
      }
      if (claim.oldUnits() == null || claim.newUnits() == null || claim.oldUnits().equals(claim.newUnits())) {
        return null;
      }
      return claim.newUnits() > claim.oldUnits() ? SecurityActionStepEvent.SPLIT
          : SecurityActionStepEvent.REVERSE_SPLIT;
    }
    return event;
  }

  private static Optional<LocalDate> dateOf(StepClaim claim) {
    try {
      return claim.date() == null ? Optional.empty() : Optional.of(LocalDate.parse(claim.date()));
    } catch (DateTimeParseException _) {
      return Optional.empty();
    }
  }

  // ---- one source

  private static Optional<Proof> prove(Chain chain, SecurityActionStepEvent event, StepClaim claim,
      SourceDocument document, Reference reference) {
    String ids = document.text(reference.ids()).orElse(null);
    String national = claim.isinOld() == null ? SecurityIdentifiers.nationalOf(chain.security().getIsin())
        : SecurityIdentifiers.nationalOfStated(claim.isinOld()).orElse(null);
    if (ids == null || national == null) {
      return Optional.empty();
    }
    OptionalInt idsAt = event == SecurityActionStepEvent.ISIN_CHANGE
        ? changedIdentifiers(ids, national, SecurityIdentifiers.nationalOfStated(claim.isinNew()).orElse(null))
        : namesOld(chain.security(), ids, national);
    String isinOld = Optional.ofNullable(chain.isinByNational().get(national))
        .or(() -> SecurityIdentifiers.resolve(national, ids, chain.security().getIsin())).orElse(null);
    Optional<String> dateText = document.text(reference.date());
    Optional<String> termsText = document.text(reference.terms());
    LocalDate date = dateOf(claim).orElse(null);
    OptionalInt dateAt = date == null || dateText.isEmpty() ? OptionalInt.empty()
        : QuotationMatcher.date(dateText.get(), date);
    OptionalInt termsAt = termsText.isEmpty() ? OptionalInt.empty() : terms(event, claim, termsText.get());
    if (idsAt.isEmpty() || isinOld == null || date != null && dateAt.isEmpty()
        || hasTerms(claim) && termsAt.isEmpty()) {
      return Optional.empty();
    }
    String quoted = String.join("\n", ids, dateText.orElse(""), termsText.orElse(""));
    return step(chain, event, claim, document, isinOld, date,
        event == SecurityActionStepEvent.ISIN_CHANGE ? ids : document.fullText(), quoted)
            .map(step -> new Proof(step,
                new SecurityActionEvidence(document.url(), document.title(), document.retrievedAt(),
                    document.lines().get(reference.ids().getFirst() - 1).page(),
                    QuotationMatcher.cut(ids, idsAt.getAsInt()),
                    dateAt.isEmpty() ? null : QuotationMatcher.cut(dateText.get(), dateAt.getAsInt()),
                    termsAt.isEmpty() ? null : QuotationMatcher.cut(termsText.get(), termsAt.getAsInt()),
                    FRACTIONS_IN_CASH.matcher(document.fullText()).find())));
  }

  /** The lines name exactly the old and the new security. */
  private static OptionalInt changedIdentifiers(String text, String nationalOld, String nationalNew) {
    return nationalNew != null && SecurityIdentifiers.nationalNumbers(text).equals(Set.of(nationalOld, nationalNew))
        ? SecurityIdentifiers.find(text).stream().mapToInt(SecurityIdentifiers.Found::start).min()
        : OptionalInt.empty();
  }

  /** The lines name the old security; ticker and name are known of the instrument of the case only. */
  private static OptionalInt namesOld(Security security, String text, String national) {
    OptionalInt identifier = SecurityIdentifiers.find(text).stream().filter(found -> found.national().equals(national))
        .mapToInt(SecurityIdentifiers.Found::start).min();
    if (identifier.isPresent() || !SecurityIdentifiers.nationalOf(security.getIsin()).equals(national)) {
      return identifier;
    }
    OptionalInt ticker = isBlank(security.getTickerSymbol()) ? OptionalInt.empty()
        : QuotationMatcher.word(text, security.getTickerSymbol());
    return ticker.isPresent() || isBlank(security.getName()) ? ticker : QuotationMatcher.word(text, security.getName());
  }

  private static boolean isBlank(String text) {
    return text == null || text.isBlank();
  }

  // ---- terms

  private static boolean hasTerms(StepClaim claim) {
    return claim.oldUnits() != null || claim.newUnits() != null || claim.cashAmount() != null
        || claim.targets().stream().anyMatch(target -> target.oldUnits() != null || target.newUnits() != null);
  }

  /** Position of the first term when the lines contain all of them. */
  private static OptionalInt terms(SecurityActionStepEvent event, StepClaim claim, String text) {
    List<OptionalInt> found = new ArrayList<>();
    if (event == SecurityActionStepEvent.SPIN_OFF) {
      claim.targets().forEach(target -> addRatio(found, text, target.oldUnits(), target.newUnits()));
    } else {
      addRatio(found, text, claim.oldUnits(), claim.newUnits());
    }
    if (claim.cashAmount() != null) {
      found.add(QuotationMatcher.number(text, claim.cashAmount()));
    }
    return found.stream().anyMatch(OptionalInt::isEmpty) ? OptionalInt.empty()
        : found.stream().mapToInt(OptionalInt::getAsInt).min();
  }

  private static void addRatio(List<OptionalInt> found, String text, Double oldUnits, Double newUnits) {
    if (oldUnits != null && oldUnits.equals(newUnits)) {
      found.add(QuotationMatcher.unchangedUnits(text));
    } else {
      if (oldUnits != null) {
        found.add(QuotationMatcher.number(text, oldUnits));
      }
      if (newUnits != null) {
        found.add(QuotationMatcher.number(text, newUnits));
      }
    }
  }

  /** Converts units with decimals into whole numbers, none when one is missing or cannot be converted. */
  private static Terms toTerms(Double oldUnits, Double newUnits) {
    if (oldUnits == null || newUnits == null || !(oldUnits > 0) || !(newUnits > 0)) {
      return Terms.NONE;
    }
    for (double scale = 1; scale <= MAX_RATIO_SCALE; scale *= 10) {
      double from = oldUnits * scale;
      double to = newUnits * scale;
      if (Math.max(from, to) > Integer.MAX_VALUE) {
        break;
      }
      if (isWhole(from) && isWhole(to)) {
        return new Terms((int) Math.rint(from), (int) Math.rint(to));
      }
    }
    return Terms.NONE;
  }

  private static boolean isWhole(double number) {
    return Math.abs(number - Math.rint(number)) <= 1e-9 * number;
  }

  // ---- the step

  /**
   * @param naming text that has to name the targets
   * @param quoted the quoted lines, which have to name a currency for it to be taken over
   */
  private static Optional<SecurityActionStep> step(Chain chain, SecurityActionStepEvent event, StepClaim claim,
      SourceDocument document, String isinOld, LocalDate date, String naming, String quoted) {
    String currencyOld = chain.currencyOf(isinOld);
    String isinNew = null;
    boolean hasTarget = event == SecurityActionStepEvent.ISIN_CHANGE || event == SecurityActionStepEvent.MERGER;
    if (hasTarget && claim.isinNew() != null) {
      isinNew = resolveTarget(claim.isinNew(), naming, chain).orElse(null);
      if (isinNew == null || isinNew.equals(isinOld)) {
        return Optional.empty();
      }
    }
    List<Allotment> allotments = new ArrayList<>();
    if (event == SecurityActionStepEvent.SPIN_OFF) {
      for (TargetClaim target : claim.targets()) {
        String isin = target.isin() == null ? null : resolveTarget(target.isin(), naming, chain).orElse(null);
        if (target.isin() != null && (isin == null || isin.equals(isinOld))) {
          return Optional.empty();
        }
        Terms terms = toTerms(target.oldUnits(), target.newUnits());
        allotments.add(
            new Allotment(isin, quotedCurrency(target.currency(), quoted), terms.fromFactor(), terms.toFactor(), null));
      }
    }
    Terms terms = event == SecurityActionStepEvent.SPIN_OFF ? Terms.NONE : toTerms(claim.oldUnits(), claim.newUnits());
    Double cash = event == SecurityActionStepEvent.MERGER ? claim.cashAmount() : null;
    if (cash != null && !cash.equals(0.0) && !cashInCurrency(claim, currencyOld)) {
      // GT stores the cash in the currency of the old instrument. Without it the shares alone would look complete
      cash = null;
      terms = Terms.NONE;
    }
    String currencyNew = event == SecurityActionStepEvent.ISIN_CHANGE ? currencyOld
        : isinNew == null ? null : quotedCurrency(claim.currencyNew(), quoted);
    return Optional.of(new SecurityActionStep(event, date, isinOld, currencyOld, isinNew, currencyNew,
        terms.fromFactor(), terms.toFactor(), null, cash, allotments, List.of()));
  }

  private static boolean cashInCurrency(StepClaim claim, String currency) {
    return claim.cashCurrency() != null && claim.cashCurrency().equals(currency);
  }

  private static Optional<String> resolveTarget(String stated, String naming, Chain chain) {
    return SecurityIdentifiers.nationalOfStated(stated)
        .flatMap(national -> SecurityIdentifiers.resolve(national, naming, chain.security().getIsin()));
  }

  private static String quotedCurrency(String currency, String quoted) {
    return !isBlank(currency) && QuotationMatcher.word(quoted, currency).isPresent() ? currency : null;
  }
}
