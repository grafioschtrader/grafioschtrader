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
import grafioschtrader.research.QuotationMatcher;
import grafioschtrader.research.RenumberedSecurity;
import grafioschtrader.research.SecurityIdentifiers;
import grafioschtrader.research.SecurityNames;
import grafioschtrader.research.SourceDocument;
import grafioschtrader.research.SourceReference;
import grafioschtrader.securityaction.research.ResearchAnswer.StepClaim;
import grafioschtrader.securityaction.research.ResearchAnswer.TargetClaim;
import grafioschtrader.service.SecurityActionStepCheck;
import grafioschtrader.types.SecurityActionStepEvent;

/**
 * Turns the steps a model claims into steps of a proposal. A step counts only if the lines the model names contain its
 * identifiers, its date and its terms; the server copies these lines as quotations. It cannot tell in which direction a
 * ratio applies or who publishes the source, which stays with the administrator.
 *
 * <p>
 * The old and the new identifier of a changed ISIN have to stand together, because a notice may list many securities.
 * They may stand apart only on a page about this one security, and only when the new identifier is the reported one.
 * The ratio may come from a second source that names the security and the same date. A merger counts without the ISIN
 * of the successor when the source states its name, and a second source may connect this name with an ISIN.
 * </p>
 */
@Component
public class ResearchStepVerifier {

  public static final int MAX_STEPS = 3;

  /** A ratio with decimals is stored as whole numbers, enlarged by at most this factor. */
  private static final double MAX_RATIO_SCALE = 1e8;

  /** Length of a name that can identify the successor of a merger. */
  private static final int MIN_NAME = 5;
  private static final int MAX_NAME = 150;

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
  public record Verified(List<SecurityActionStep> steps, int dropped) {
  }

  /** A line that names the share behind a depositary receipt, e.g. {@code ORD ISIN | NL0012088579}. */
  private static final Pattern UNDERLYING_SHARE = Pattern
      .compile("(?i)^\\W*(?:ORD|ordinary(?: shares?)?|underlying(?: shares?)?) (?:ISIN|CUSIP)\\b.*");

  /** Lines that name the identifiers of a step, and the quotation that shows them. */
  private record Naming(String text, String quotation) {
  }

  /** What a source proves: the step with the identifiers as the source states them, and the quotations. */
  private record Proof(SecurityActionStep step, List<SecurityActionEvidence> evidence) {
  }

  /** The successor of a merger with the quotation that connects its name with its ISIN. */
  private record Successor(String isin, SecurityActionEvidence evidence) {
  }

  /** The units and the cash of a claim after the conversion into the notation of GT. */
  private record Terms(Integer fromFactor, Integer toFactor) {
    private static final Terms NONE = new Terms(null, null);
  }

  /**
   * The chain so far: the instruments the case and the proved steps name, with their currency, and whether a source
   * names other numbers of the issuer only, such as the one after a reverse split.
   */
  private record Chain(Security security, String target, boolean renumbered, Map<String, String> isinByNational,
      Map<String, String> currencyByIsin) {

    private Chain(Security security, String target, boolean renumbered) {
      this(security, target, renumbered, new HashMap<>(), new HashMap<>());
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
  public Verified verify(Security security, String target, List<StepClaim> claims,
      Map<String, SourceDocument> documents) {
    Chain chain = new Chain(security, target, documents.values().stream()
        .anyMatch(document -> RenumberedSecurity.namesOnlyOthersOfIssuer(document, security.getIsin())));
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
    for (SourceReference reference : claim.sources()) {
      SourceDocument document = reference == null ? null : documents.get(reference.source());
      Optional<Proof> proof = document == null ? Optional.empty()
          : prove(chain, event, claim, document, reference, termsOfOther(event, claim, reference, documents),
              successorOfOther(chain, event, claim, reference, documents));
      if (proof.isPresent() && stepCheck.isPlausible(proof.get().step())) {
        SecurityActionStep step = proof.get().step().withEvidence(proof.get().evidence());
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

  /**
   * @param otherTerms     quotation of another source that states the ratio, used when this one does not
   * @param otherSuccessor the successor as another source identifies it, used when this one states only its name
   */
  private static Optional<Proof> prove(Chain chain, SecurityActionStepEvent event, StepClaim claim,
      SourceDocument document, SourceReference reference, Optional<SecurityActionEvidence> otherTerms,
      Optional<Successor> otherSuccessor) {
    String national = claim.isinOld() == null ? SecurityIdentifiers.nationalOf(chain.security().getIsin())
        : SecurityIdentifiers.nationalOfStated(claim.isinOld()).orElse(null);
    Naming naming = national == null ? null : naming(chain, event, claim, document, reference, national).orElse(null);
    if (naming == null) {
      return Optional.empty();
    }
    String ids = naming.text();
    String isinOld = Optional.ofNullable(chain.isinByNational().get(national))
        .or(() -> SecurityIdentifiers.resolve(national, ids, chain.security().getIsin())).orElse(null);
    Optional<String> dateText = document.text(reference.date());
    Optional<String> termsText = document.text(reference.terms());
    LocalDate date = dateOf(claim).orElse(null);
    OptionalInt dateAt = date == null || dateText.isEmpty() ? OptionalInt.empty()
        : QuotationMatcher.date(dateText.get(), date);
    OptionalInt termsAt = termsText.isEmpty() ? OptionalInt.empty() : terms(event, claim, termsText.get());
    boolean needsOtherTerms = hasTerms(claim) && termsAt.isEmpty();
    if (isinOld == null || date != null && dateAt.isEmpty() || needsOtherTerms && otherTerms.isEmpty()) {
      return Optional.empty();
    }
    SecurityActionEvidence evidence = new SecurityActionEvidence(document.url(), document.title(),
        document.retrievedAt(), document.lines().get(reference.ids().getFirst() - 1).page(), naming.quotation(),
        dateAt.isEmpty() ? null : QuotationMatcher.cut(dateText.get(), dateAt.getAsInt()),
        termsAt.isEmpty() ? null : QuotationMatcher.cut(termsText.get(), termsAt.getAsInt()),
        FRACTIONS_IN_CASH.matcher(document.fullText()).find());
    String quoted = String.join("\n", ids, dateText.orElse(""), termsText.orElse(""));
    String target = event == SecurityActionStepEvent.ISIN_CHANGE ? ids : document.fullText();
    String successorName = event == SecurityActionStepEvent.MERGER ? successorName(chain, claim, quoted) : null;
    boolean identifiedByOther = successorName != null && otherSuccessor.isPresent()
        && resolveTarget(claim.isinNew(), target, chain).isEmpty();
    return step(chain, event, claim, isinOld, date,
        identifiedByOther ? target + "\n" + otherSuccessor.get().isin() : target, quoted, successorName)
            .map(step -> new Proof(step, needsOtherTerms ? List.of(evidence, otherTerms.get())
                : identifiedByOther ? List.of(evidence, otherSuccessor.get().evidence()) : List.of(evidence)));
  }

  /** The name of the successor as long as the quoted lines contain it and it is not the name of the old security. */
  private static String successorName(Chain chain, StepClaim claim, String quoted) {
    String name = isBlank(claim.successor()) ? "" : claim.successor().strip();
    boolean stated = name.length() >= MIN_NAME && name.length() <= MAX_NAME
        && QuotationMatcher.word(quoted, name).isPresent();
    return stated && !names(name, chain.security().getName()) && !names(chain.security().getName(), name) ? name : null;
  }

  private static boolean names(String text, String name) {
    return !isBlank(text) && !isBlank(name)
        && (QuotationMatcher.word(text, name).isPresent() || SecurityNames.find(text, name).isPresent());
  }

  /**
   * The successor of a merger in another referenced source, whose lines state its name and its ISIN and no other
   * identifier. The notice of a merger often names both funds without their ISINs.
   */
  private static Optional<Successor> successorOfOther(Chain chain, SecurityActionStepEvent event, StepClaim claim,
      SourceReference reference, Map<String, SourceDocument> documents) {
    String national = SecurityIdentifiers.nationalOfStated(claim.isinNew()).orElse(null);
    if (event != SecurityActionStepEvent.MERGER || national == null || isBlank(claim.successor())) {
      return Optional.empty();
    }
    return claim.sources().stream()
        .filter(other -> other != null && documents.containsKey(other.source())
            && !other.source().equals(reference.source()))
        .map(other -> successor(chain, claim, documents.get(other.source()), other, national)).flatMap(Optional::stream)
        .findFirst();
  }

  private static Optional<Successor> successor(Chain chain, StepClaim claim, SourceDocument document,
      SourceReference reference, String national) {
    String ids = document.text(reference.ids()).orElse("");
    Optional<String> isin = SecurityIdentifiers.resolve(national, ids, chain.security().getIsin());
    if (isin.isEmpty() || !namesOnly(ids, Set.of(national)) || !names(ids, claim.successor())) {
      return Optional.empty();
    }
    int position = SecurityIdentifiers.find(ids).getFirst().start();
    return Optional.of(new Successor(isin.get(),
        new SecurityActionEvidence(document.url(), document.title(), document.retrievedAt(),
            document.lines().get(reference.ids().getFirst() - 1).page(), QuotationMatcher.cut(ids, position), null,
            null, false)));
  }

  /** The identifiers in the referenced lines, or those of a changed ISIN that stand apart on a page of their own. */
  private static Optional<Naming> naming(Chain chain, SecurityActionStepEvent event, StepClaim claim,
      SourceDocument document, SourceReference reference, String national) {
    String ids = document.text(reference.ids()).orElse(null);
    if (ids == null) {
      return Optional.empty();
    }
    if (event != SecurityActionStepEvent.ISIN_CHANGE) {
      return naming(ids, namesOld(chain.security(), ids, national, !hasTermsOfNewUnits(chain, event)));
    }
    String nationalNew = SecurityIdentifiers.nationalOfStated(claim.isinNew()).orElse(null);
    if (nationalNew == null || nationalNew.equals(national)) {
      return Optional.empty();
    }
    return naming(ids, changedIdentifiers(ids, national, nationalNew))
        .or(() -> separateIdentifiers(chain, document, ids, national, nationalNew));
  }

  /**
   * Whether name and ticker leave open which units the terms apply to. After a reverse split the cash per share is that
   * of the new share, and it would be a multiple of the right amount for the old one.
   */
  private static boolean hasTermsOfNewUnits(Chain chain, SecurityActionStepEvent event) {
    return chain.renumbered() && (event == SecurityActionStepEvent.MERGER || event == SecurityActionStepEvent.SPIN_OFF);
  }

  private static Optional<Naming> naming(String ids, OptionalInt position) {
    return position.isEmpty() ? Optional.empty()
        : Optional.of(new Naming(ids, QuotationMatcher.cut(ids, position.getAsInt())));
  }

  /**
   * The first line with the old and the first with the new identifier of a page about this one security. The case
   * itself has to know both, the old one from the instrument or a proved step and the new one as the reported ISIN.
   */
  private static Optional<Naming> separateIdentifiers(Chain chain, SourceDocument document, String ids,
      String nationalOld, String nationalNew) {
    if (chain.target() == null || !chain.isinByNational().containsKey(nationalOld)
        || !nationalNew.equals(SecurityIdentifiers.nationalOf(chain.target()))
        || !namesOnly(ids, Set.of(nationalOld, nationalNew))) {
      return Optional.empty();
    }
    String lineOld = null;
    String lineNew = null;
    for (SourceDocument.SourceLine line : document.lines()) {
      Set<String> named = new HashSet<>(SecurityIdentifiers.nationalNumbers(line.text()));
      boolean namesOld = named.remove(nationalOld);
      boolean namesNew = named.remove(nationalNew);
      if (!named.isEmpty() && (namesOld || namesNew || !UNDERLYING_SHARE.matcher(line.text()).matches())) {
        return Optional.empty();
      }
      lineOld = lineOld == null && namesOld ? line.text() : lineOld;
      lineNew = lineNew == null && namesNew ? line.text() : lineNew;
    }
    return lineOld == null || lineNew == null ? Optional.empty()
        : Optional.of(new Naming(lineOld + "\n" + lineNew,
            cutToHalf(lineOld, nationalOld) + "\n" + cutToHalf(lineNew, nationalNew)));
  }

  private static String cutToHalf(String line, String national) {
    int position = SecurityIdentifiers.find(line).stream().filter(found -> found.national().equals(national))
        .mapToInt(SecurityIdentifiers.Found::start).min().orElse(0);
    return QuotationMatcher.cut(line, position, QuotationMatcher.MAX_QUOTATION / 2);
  }

  /** The text names at least one of the securities and no other. */
  private static boolean namesOnly(String text, Set<String> nationals) {
    Set<String> named = SecurityIdentifiers.nationalNumbers(text);
    return !named.isEmpty() && nationals.containsAll(named);
  }

  /**
   * The quotation of another referenced source that states the ratio of a changed ISIN. It has to name the old or the
   * new security, no other one, and the date of the step.
   */
  private static Optional<SecurityActionEvidence> termsOfOther(SecurityActionStepEvent event, StepClaim claim,
      SourceReference reference, Map<String, SourceDocument> documents) {
    Optional<String> nationalOld = SecurityIdentifiers.nationalOfStated(claim.isinOld());
    Optional<String> nationalNew = SecurityIdentifiers.nationalOfStated(claim.isinNew());
    LocalDate date = dateOf(claim).orElse(null);
    if (event != SecurityActionStepEvent.ISIN_CHANGE || nationalOld.isEmpty() || nationalNew.isEmpty() || date == null
        || !hasTerms(claim)) {
      return Optional.empty();
    }
    Set<String> nationals = Set.of(nationalOld.get(), nationalNew.get());
    return claim.sources().stream()
        .filter(other -> other != null && documents.containsKey(other.source())
            && !other.source().equals(reference.source()))
        .map(other -> termsEvidence(claim, documents.get(other.source()), other, nationals, date))
        .flatMap(Optional::stream).findFirst();
  }

  private static Optional<SecurityActionEvidence> termsEvidence(StepClaim claim, SourceDocument document,
      SourceReference reference, Set<String> nationals, LocalDate date) {
    String ids = document.text(reference.ids()).orElse("");
    String dateText = document.text(reference.date()).orElse("");
    String termsText = document.text(reference.terms()).orElse("");
    OptionalInt dateAt = QuotationMatcher.date(dateText, date);
    OptionalInt termsAt = terms(SecurityActionStepEvent.ISIN_CHANGE, claim, termsText);
    if (!namesOnly(ids, nationals) || dateAt.isEmpty() || termsAt.isEmpty()) {
      return Optional.empty();
    }
    int idsAt = SecurityIdentifiers.find(ids).stream().mapToInt(SecurityIdentifiers.Found::start).min().orElse(0);
    return Optional.of(new SecurityActionEvidence(document.url(), document.title(), document.retrievedAt(),
        document.lines().get(reference.ids().getFirst() - 1).page(), QuotationMatcher.cut(ids, idsAt),
        QuotationMatcher.cut(dateText, dateAt.getAsInt()), QuotationMatcher.cut(termsText, termsAt.getAsInt()),
        FRACTIONS_IN_CASH.matcher(document.fullText()).find()));
  }

  /** The lines name exactly the old and the new security. */
  private static OptionalInt changedIdentifiers(String text, String nationalOld, String nationalNew) {
    return SecurityIdentifiers.nationalNumbers(text).equals(Set.of(nationalOld, nationalNew))
        ? SecurityIdentifiers.find(text).stream().mapToInt(SecurityIdentifiers.Found::start).min()
        : OptionalInt.empty();
  }

  /** The lines name the old security; ticker and name are known of the instrument of the case only. */
  private static OptionalInt namesOld(Security security, String text, String national, boolean byName) {
    OptionalInt identifier = SecurityIdentifiers.find(text).stream().filter(found -> found.national().equals(national))
        .mapToInt(SecurityIdentifiers.Found::start).min();
    if (identifier.isPresent() || !byName || !SecurityIdentifiers.nationalOf(security.getIsin()).equals(national)) {
      return identifier;
    }
    OptionalInt ticker = isBlank(security.getTickerSymbol()) ? OptionalInt.empty()
        : QuotationMatcher.word(text, security.getTickerSymbol());
    if (ticker.isPresent() || isBlank(security.getName())) {
      return ticker;
    }
    OptionalInt name = QuotationMatcher.word(text, security.getName());
    // Another spelling counts only where no identifier shows that the lines speak of another security
    return name.isPresent() || !SecurityIdentifiers.find(text).isEmpty() ? name
        : SecurityNames.find(text, security.getName());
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
      String isinOld, LocalDate date, String naming, String quoted, String successorName) {
    String currencyOld = chain.currencyOf(isinOld);
    String isinNew = null;
    boolean hasTarget = event == SecurityActionStepEvent.ISIN_CHANGE || event == SecurityActionStepEvent.MERGER;
    if (hasTarget && claim.isinNew() != null) {
      isinNew = resolveTarget(claim.isinNew(), naming, chain).orElse(null);
      if (isinNew == null && successorName == null || isinOld.equals(isinNew)) {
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
        terms.fromFactor(), terms.toFactor(), null, cash, allotments, List.of()).withSuccessorName(successorName));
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
