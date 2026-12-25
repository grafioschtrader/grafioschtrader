package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.springframework.ai.chat.prompt.Prompt;

import grafioschtrader.defect.DefectEventVerifier.Subject;
import grafioschtrader.defect.DefectResearchAnswer.DefectSearchTerm;
import grafioschtrader.defect.DefectResearchAnswer.Result;
import grafioschtrader.defect.DefectResearchAssignment.Finding;
import grafioschtrader.dto.DefectResearchResult.Event;
import grafioschtrader.dto.OtherListing;
import grafioschtrader.dto.RecordedSplit;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.research.IssuerNotices;
import grafioschtrader.research.RenumberedSecurity;
import grafioschtrader.research.ResearchAssignment;
import grafioschtrader.research.ResearchMaterial;
import grafioschtrader.research.ResearchRequest;
import grafioschtrader.research.SecurityActionWebSearch.Hit;
import grafioschtrader.research.SecurityIdentifiers;
import grafioschtrader.research.SecurityNames;
import grafioschtrader.research.SourceDocument;
import grafioschtrader.research.SourceReader;
import grafioschtrader.research.WebResearchRun;
import grafioschtrader.securityaction.research.ResearchAnswer.SearchTerm;
import grafioschtrader.securityaction.research.ResearchStepVerifier;
import grafioschtrader.types.AIRequestPurpose;

/**
 * The research into the cause of a security's defects: it looks for events that ended its prices and for security
 * actions that replaced it.
 *
 * @param researched    the case as it was at the start of the run
 * @param eventVerifier checks the claimed events
 * @param stepVerifier  checks the claimed security actions
 * @param unchanged     tells whether the security is still the one the run has started for
 * @param language      language in which the model explains the case
 */
record DefectResearchAssignment(Case researched, DefectEventVerifier eventVerifier, ResearchStepVerifier stepVerifier,
    BooleanSupplier unchanged, Locale language) implements ResearchAssignment<DefectResearchAnswer, Finding> {

  static final String FAILED_CHANGED = "gt.defect.research.changed";

  private static final String FIRST_EVENTS = "delisting OR liquidation OR insolvency OR merger OR redemption OR suspension";
  private static final String SECOND_EVENTS = "merged OR merger OR acquired OR liquidation OR delisted";
  private static final String NEW_CUSIP = "\"reverse split\" new CUSIP";
  private static final String NEW_ISIN = "\"reverse split\" OR \"new ISIN\" OR \"ISIN change\"";
  /** Years before the last price within which a reverse split may explain that its price source has ended. */
  private static final int REPLACING_SPLIT_YEARS = 3;
  /** For a security that lost its own exchange only; such notices are published mainly by German exchanges. */
  private static final String FIRST_VENUE_EVENTS = "delisting OR \"end of trading\" OR Handelseinstellung OR \"Widerruf der Zulassung\"";

  /**
   * The case of a security.
   *
   * @param lastPrice    day of the newest price a connector delivered, null without one
   * @param today        the current day in UTC
   * @param recorded     the recorded security actions of the security
   * @param splits       its recorded splits, ascending by date
   * @param venues       the trading venues data providers list for the security, empty when none is known
   * @param otherListing the security under another ISIN at a data provider, null when none names one
   */
  record Case(Security security, LocalDate lastPrice, LocalDate today, List<SecurityActionStep> recorded,
      List<RecordedSplit> splits, List<TradingVenue> venues, OtherListing otherListing) {

    /** The case with the answers of the data providers. */
    Case with(TradingVenueService.Lookup lookup) {
      return new Case(security, lastPrice, today, recorded, splits, lookup.venues().venues(), lookup.otherListing());
    }

    /**
     * The latest reverse split that may have replaced the ISIN. A venue with a later price under the ISIN shows that it
     * is still in use.
     */
    Optional<RecordedSplit> replacingSplit() {
      LocalDate from = (lastPrice == null ? today : lastPrice).minusYears(REPLACING_SPLIT_YEARS);
      return splits.reversed().stream()
          .filter(split -> split.isReverse() && !split.date().isBefore(from) && !split.date().isAfter(today)
              && venues.stream().map(TradingVenue::lastPriceDate)
                  .noneMatch(quoted -> quoted != null && quoted.isAfter(split.date())))
          .findFirst();
    }

    /** Day of the latest price at a venue where the security is still quoted, null when there is none. */
    LocalDate lastQuoted() {
      return venues.stream().filter(TradingVenue::active).map(TradingVenue::lastPriceDate).max(LocalDate::compareTo)
          .orElse(null);
    }

    /** Whether the security has lost its own exchange while others still quote it. */
    private boolean lostOwnVenue() {
      return lastQuoted() != null && venues.stream().noneMatch(venue -> venue.currentVenue() && venue.active());
    }

    /** The exchange of the security as the data providers name it, otherwise its GT name. */
    private String ownVenueName() {
      return venues.stream().filter(TradingVenue::currentVenue).map(TradingVenue::tradingVenue).findFirst()
          .orElse(security.getStockexchange().getName());
    }
  }

  /** What a run has found; the outcome follows only when the steps have been taken over. */
  record Finding(List<Event> events, int droppedEvents, List<SecurityActionStep> steps, int droppedSteps, String model,
      List<String> urls, String openPoints, String explanation) {
  }

  @Override
  public Security security() {
    return researched.security();
  }

  @Override
  public String label() {
    return "defective security " + security().getIdSecuritycurrency();
  }

  @Override
  public AIRequestPurpose purpose() {
    return AIRequestPurpose.RESEARCH_DEFECT_CAUSE;
  }

  @Override
  public boolean isUnchanged() {
    return unchanged.getAsBoolean();
  }

  @Override
  public String changedKey() {
    return FAILED_CHANGED;
  }

  /** The name stands last, because the search cuts off a text that is too long. */
  @Override
  public String firstQuery() {
    List<String> terms = new ArrayList<>(WebResearchRun.isinTerms(security().getIsin()));
    WebResearchRun.addText(terms, security().getTickerSymbol());
    if (researched.lostOwnVenue()) {
      terms.add(FIRST_VENUE_EVENTS);
      WebResearchRun.addText(terms, researched.ownVenueName());
    } else {
      terms.add(FIRST_EVENTS);
    }
    addYear(terms);
    WebResearchRun.addText(terms, SecurityNames.forSearch(security().getName()));
    return String.join(" ", terms);
  }

  /** The year of the last price leads to the notices of this time instead of to pages of today. */
  private void addYear(List<String> terms) {
    if (researched.lastPrice() != null) {
      terms.add(String.valueOf(researched.lastPrice().getYear()));
    }
  }

  /** Without the ISIN, which pages about a former instrument often do not state. */
  @Override
  public Optional<String> secondQuery() {
    List<String> terms = new ArrayList<>();
    WebResearchRun.addText(terms, SecurityNames.forSearchWithoutIssuer(security().getName()));
    terms.add(SECOND_EVENTS);
    addYear(terms);
    return Optional.of(String.join(" ", terms));
  }

  /**
   * Looks for the change of the number when a data provider or a source names the security under another one, or when a
   * recorded reverse split has probably replaced it.
   */
  @Override
  public Optional<FollowUp> followUp(Collection<SourceDocument> documents) {
    if (researched.recorded().stream().anyMatch(SecurityActionStep::leadsToSuccessor)) {
      return Optional.empty();
    }
    OtherListing listing = researched.otherListing();
    if (listing != null) {
      return changeOfNumber(listing.isin(), documents,
          "The data provider " + listing.provider() + " lists the instrument under the ISIN " + listing.isin());
    }
    Optional<RenumberedSecurity> renumbered = documents.stream().map(document -> RenumberedSecurity.find(document,
        security().getIsin(), security().getTickerSymbol(), security().getName())).flatMap(Optional::stream)
        .findFirst();
    if (renumbered.isPresent()) {
      return changeOfNumber(renumbered.get().isin(), documents,
          "A source names the instrument under the newer CUSIP " + renumbered.get().national());
    }
    return researched.replacingSplit().map(split -> changeOfNumber(null,
        "The recorded reverse split of " + split.date() + " has probably replaced the number of the instrument"));
  }

  /** The search for a known new number, which is needless once a source names both. */
  private Optional<FollowUp> changeOfNumber(String isinNew, Collection<SourceDocument> documents, String reason) {
    List<String> both = List.of(SecurityIdentifiers.nationalOf(security().getIsin()),
        SecurityIdentifiers.nationalOf(isinNew));
    return documents.stream().map(document -> SecurityIdentifiers.nationalNumbers(document.fullText()))
        .anyMatch(stated -> stated.containsAll(both)) ? Optional.empty() : Optional.of(changeOfNumber(isinNew, reason));
  }

  private FollowUp changeOfNumber(String isinNew, String reason) {
    List<String> isins = isinNew == null ? List.of(security().getIsin()) : List.of(security().getIsin(), isinNew);
    List<String> cusips = isins.stream().map(SecurityIdentifiers::cusipOf).flatMap(Optional::stream).toList();
    boolean named = cusips.size() == isins.size();
    List<String> terms = new ArrayList<>(named ? cusips : isins);
    WebResearchRun.addText(terms, security().getTickerSymbol());
    terms.add(named ? NEW_CUSIP : NEW_ISIN);
    researched.replacingSplit().ifPresent(split -> terms.add(String.valueOf(split.date().getYear())));
    WebResearchRun.addText(terms, SecurityNames.forSearch(security().getName()));
    return new FollowUp(String.join(" ", terms), reason + ", so a search for the change of the number was made.");
  }

  @Override
  public boolean isUnexplained(Finding finding) {
    return finding.events().isEmpty() && finding.steps().isEmpty();
  }

  @Override
  public List<Hit> knownDocuments(SourceReader reader) {
    return IssuerNotices.find(reader, security().getProductLink(), security().getName(), researched.lastPrice());
  }

  @Override
  public Collection<String> knownIsins() {
    Set<String> isins = new LinkedHashSet<>(List.of(security().getIsin()));
    researched.recorded().forEach(step -> isins.addAll(step.targets()));
    Optional.ofNullable(researched.otherListing()).map(OtherListing::isin).ifPresent(isins::add);
    return isins;
  }

  @Override
  public Collection<String> knownSymbols() {
    return Optional.ofNullable(researched.otherListing()).map(OtherListing::symbol).stream().toList();
  }

  @Override
  public String eventText(String event) {
    return DefectSearchTerm.textOf(event).or(() -> SearchTerm.textOf(event)).orElse(DefectSearchTerm.DELISTING.text());
  }

  @Override
  public Set<String> lineTerms() {
    Set<String> terms = WebResearchRun.lineTerms(security(), knownIsins());
    Optional.ofNullable(SecurityNames.forLines(security().getName())).ifPresent(terms::add);
    terms.addAll(knownSymbols());
    return terms;
  }

  @Override
  public Prompt prompt(ResearchMaterial material, boolean lastRound) {
    return DefectResearchPrompt.build(researched, language, material, lastRound);
  }

  @Override
  public Class<DefectResearchAnswer> answerType() {
    return DefectResearchAnswer.class;
  }

  @Override
  public ResearchRequest requestOf(DefectResearchAnswer answer) {
    return answer.request();
  }

  @Override
  public Optional<Finding> finding(DefectResearchAnswer answer, Map<String, SourceDocument> documents, String model) {
    return answer.result() == null ? Optional.empty() : Optional.of(finding(answer.result(), documents, model));
  }

  private Finding finding(Result result, Map<String, SourceDocument> documents, String model) {
    var subject = new Subject(security().getIsin(), security().getTickerSymbol(), security().getName(),
        researched.lastPrice(), researched.today(), researched.lastQuoted());
    DefectEventVerifier.Verified events = eventVerifier.verify(subject, result.events(), documents);
    ResearchStepVerifier.Verified steps = stepVerifier.verify(security(), null, result.steps(), documents);
    return new Finding(events.events(), events.dropped(), steps.steps(), steps.dropped(), model,
        documents.values().stream().map(SourceDocument::url).distinct().toList(),
        WebResearchRun.openPoints(result.openPoints()), WebResearchRun.explanation(result.explanation()));
  }
}
