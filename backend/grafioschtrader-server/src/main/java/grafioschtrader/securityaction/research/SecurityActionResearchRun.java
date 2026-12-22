package grafioschtrader.securityaction.research;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatResponse;

import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.exceptions.TaskInterruptException;
import grafioschtrader.dto.SecurityActionResearch;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.securityaction.research.ResearchAnswer.Request;
import grafioschtrader.securityaction.research.ResearchAnswer.Result;
import grafioschtrader.securityaction.research.ResearchAnswer.SearchRequest;
import grafioschtrader.securityaction.research.ResearchAnswer.SearchTerm;
import grafioschtrader.securityaction.research.ResearchStepVerifier.Verified;
import grafioschtrader.securityaction.research.SecurityActionWebSearch.Hit;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.AIRequestPurpose;
import grafioschtrader.types.SecurityActionResearchOutcome;
import grafioschtrader.udffill.ai.AIChatModelProvider;
import grafioschtrader.udffill.ai.AIChatModelProvider.AIChatResult;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * One research of a case. It alternates between collecting sources and asking the model, within fixed limits. Nothing
 * is stored before the final answer, and no database transaction is open while the web or a model is asked.
 */
final class SecurityActionResearchRun {

  static final int MAX_SEARCHES = 3;
  static final int MAX_FETCHES = 6;
  static final int MAX_ROUNDS = 3;
  /** Sources read after a search without being asked, and sources a request may name. */
  static final int SOURCES_PER_STEP = 2;

  static final String FAILED_CHANGED = "gt.security.action.research.changed";
  static final String FAILED_BUDGET = "gt.security.action.research.budget";
  static final String FAILED_PROVIDER = "gt.security.action.research.provider";
  static final String FAILED_SEARCH = "gt.security.action.research.search";
  static final String FAILED_TIME = "gt.security.action.research.time";

  private static final int MAX_OPEN_POINTS = 300;
  private static final int MAX_IDENTIFIERS = 4;
  private static final int MAX_IDENTIFIER_LENGTH = 80;

  private static final Logger log = LoggerFactory.getLogger(SecurityActionResearchRun.class);

  /** Tolerates additional fields and a single line number in place of a pair; anything else has to fit. */
  private static final JsonMapper ANSWER_MAPPER = JsonMapper.builder()
      .enable(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
      .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  /** The services a run needs. */
  record Services(SecurityActionWebSearch webSearch, SecurityActionSearchGate searchGate, SourceReader sourceReader,
      AIChatModelProvider models, ResearchStepVerifier verifier) {
  }

  /** The case as it was at the start of the run. */
  record Case(Integer idHint, Security security, String isinTarget, List<SecurityActionStep> recorded) {
  }

  /** What a run has found. */
  record Finding(List<SecurityActionStep> steps, SecurityActionResearch research) {
  }

  /** Tells whether the case is still the one the run has started for. */
  @FunctionalInterface
  interface CaseCheck {
    boolean isUnchanged();
  }

  private final Services services;
  private final Case researched;
  private final User user;
  private final CaseCheck caseCheck;
  private final long deadline;

  private final Map<String, Hit> hits = new LinkedHashMap<>();
  private final Map<String, SourceDocument> documents = new LinkedHashMap<>();
  private final Set<String> attempted = new HashSet<>();
  /** National numbers named by the case and the sources read. */
  private final Set<String> knownNumbers = new LinkedHashSet<>();
  private int searches;

  /**
   * @param available time the task has left
   */
  SecurityActionResearchRun(Services services, Case researched, User user, CaseCheck caseCheck, Duration available) {
    this.services = services;
    this.researched = researched;
    this.user = user;
    this.caseCheck = caseCheck;
    deadline = System.nanoTime() + available.toNanos();
    addKnown(researched.security().getIsin());
    addKnown(researched.isinTarget());
    researched.recorded().forEach(step -> {
      addKnown(step.isinNew());
      step.allotments().forEach(allotment -> addKnown(allotment.isinNew()));
    });
  }

  private void addKnown(String isin) {
    SecurityIdentifiers.nationalOfStated(isin).ifPresent(knownNumbers::add);
  }

  /**
   * Researches the case.
   *
   * @return the proved steps and the outcome
   * @throws TaskBackgroundException with the message key of the cause when the run ends without a result
   * @throws TaskInterruptException  when the thread is interrupted
   */
  Finding execute() throws TaskBackgroundException {
    search(caseQuery());
    String note = "";
    for (int round = 1; round <= MAX_ROUNDS; round++) {
      boolean lastRound = round == MAX_ROUNDS;
      AIChatResult chat = ask(note, lastRound);
      ResearchAnswer answer = parse(chat.response());
      if (answer.result() != null) {
        return finding(answer.result(), chat.choice().label());
      }
      if (answer.request() == null || lastRound) {
        throw failed(FAILED_PROVIDER);
      }
      note = fulfil(answer.request());
    }
    throw failed(FAILED_PROVIDER);
  }

  // ---- limits

  /** Precedes every search, fetch and model round. */
  private void requireRunnable() throws TaskBackgroundException {
    requireNotInterrupted();
    if (!caseCheck.isUnchanged()) {
      throw failed(FAILED_CHANGED);
    }
  }

  private static void requireNotInterrupted() {
    if (Thread.currentThread().isInterrupted()) {
      throw new TaskInterruptException(new InterruptedException());
    }
  }

  private static TaskBackgroundException failed(String messageKey) {
    return new TaskBackgroundException(messageKey, false);
  }

  // ---- sources

  /** The identifiers of the case; its two ISINs with their CUSIPs, ticker and name. */
  private String caseQuery() {
    List<String> terms = new ArrayList<>(isinTerms(researched.security().getIsin()));
    terms.addAll(isinTerms(researched.isinTarget()));
    addText(terms, researched.security().getTickerSymbol());
    addText(terms, researched.security().getName());
    return String.join(" ", terms);
  }

  private static List<String> isinTerms(String isin) {
    List<String> terms = new ArrayList<>();
    addText(terms, isin);
    SecurityIdentifiers.cusipOf(isin).ifPresent(terms::add);
    return terms;
  }

  private static void addText(List<String> terms, String text) {
    if (text != null && !text.isBlank()) {
      terms.add(text.strip());
    }
  }

  private void search(String query) throws TaskBackgroundException {
    requireRunnable();
    List<Hit> found;
    try {
      services.searchGate().reserve(user);
      searches++;
      found = services.webSearch().search(query);
    } catch (LimitEntityTransactionException _) {
      throw failed(FAILED_BUDGET);
    } catch (IOException e) {
      requireNotInterrupted();
      log.warn("The search for case {} failed: {}", researched.idHint(), e.getMessage());
      throw failed(FAILED_SEARCH);
    } catch (InterruptedException e) {
      throw new TaskInterruptException(e);
    }
    List<String> added = new ArrayList<>();
    for (Hit hit : found) {
      if (hits.values().stream().noneMatch(known -> known.url().equals(hit.url()))) {
        String id = "S" + (hits.size() + 1);
        hits.put(id, hit);
        added.add(id);
      }
    }
    read(added);
  }

  /** Reads the first sources that have not been tried. */
  private int read(List<String> ids) throws TaskBackgroundException {
    int read = 0;
    for (String id : ids.stream().filter(id -> !attempted.contains(id)).limit(SOURCES_PER_STEP).toList()) {
      if (attempted.size() >= MAX_FETCHES) {
        break;
      }
      requireRunnable();
      attempted.add(id);
      Optional<SourceDocument> document = services.sourceReader().read(id, hits.get(id).url());
      if (document.isPresent()) {
        documents.put(id, document.get());
        knownNumbers.addAll(SecurityIdentifiers.nationalNumbers(document.get().fullText()));
        read++;
      }
    }
    return read;
  }

  // ---- requests of the model

  /** Fulfils a request as far as the limits and the known identifiers allow, and tells the model what became of it. */
  private String fulfil(Request request) throws TaskBackgroundException {
    if (request.search() != null) {
      Optional<String> query = searches < MAX_SEARCHES ? query(request.search()) : Optional.empty();
      if (query.isEmpty()) {
        return "The requested search was refused: it needs an identifier that occurs in the case or in a source.";
      }
      int before = documents.size();
      search(query.get());
      return "Your search was made, " + (documents.size() - before) + " new sources were read.";
    }
    List<String> ids = request.read() == null ? List.of()
        : request.read().stream().filter(hits::containsKey).distinct().toList();
    return read(ids) + " of the requested sources were read.";
  }

  /** Builds the search text from the identifiers the case or a source confirms, empty when none is left. */
  private Optional<String> query(SearchRequest request) {
    if (request.identifiers() == null) {
      return Optional.empty();
    }
    Set<String> terms = new LinkedHashSet<>();
    request.identifiers().stream().filter(identifier -> identifier != null && isKnown(identifier.strip()))
        .limit(MAX_IDENTIFIERS).map(String::strip).forEach(identifier -> {
          terms.add(identifier);
          SecurityIdentifiers.cusipOf(identifier).ifPresent(terms::add);
        });
    if (terms.isEmpty()) {
      return Optional.empty();
    }
    String event = SearchTerm.ISIN_CHANGE.text();
    for (SearchTerm term : SearchTerm.values()) {
      if (term.name().equals(request.event())) {
        event = term.text();
      }
    }
    return Optional.of(String.join(" ", terms) + " " + event);
  }

  private boolean isKnown(String identifier) {
    if (identifier.isEmpty() || identifier.length() > MAX_IDENTIFIER_LENGTH) {
      return false;
    }
    Optional<String> national = SecurityIdentifiers.nationalOfStated(identifier);
    if (national.isPresent()) {
      return knownNumbers.contains(national.get());
    }
    Security security = researched.security();
    return identifier.equalsIgnoreCase(security.getTickerSymbol()) || identifier.equalsIgnoreCase(security.getName())
        || documents.values().stream()
            .anyMatch(document -> QuotationMatcher.word(document.fullText(), identifier).isPresent());
  }

  // ---- model

  private AIChatResult ask(String note, boolean lastRound) throws TaskBackgroundException {
    requireRunnable();
    int providers = services.models().getProviders(user, AIRequestPurpose.RESEARCH_SECURITY_ACTION).size();
    if (deadline - System.nanoTime() < AIChatModelProvider.CALL_TIMEOUT.multipliedBy(providers).toNanos()) {
      throw failed(FAILED_TIME);
    }
    Set<String> failed = new HashSet<>(attempted);
    failed.removeAll(documents.keySet());
    var material = new ResearchPrompt.Material(researched.security(), researched.isinTarget(), researched.recorded(),
        hits, documents, failed, lineTerms(), note);
    try {
      return services.models().call(ResearchPrompt.build(material, lastRound), user,
          AIRequestPurpose.RESEARCH_SECURITY_ACTION);
    } catch (LimitEntityTransactionException _) {
      throw failed(FAILED_BUDGET);
    } catch (DataViolationException e) {
      requireNotInterrupted();
      String key = e.getDataViolation().getFirst().getMessageKey();
      log.warn("No model answered for case {}: {}", researched.idHint(), key);
      throw failed("gt.ai.tenant.limit.exhausted".equals(key) ? FAILED_BUDGET : FAILED_PROVIDER);
    }
  }

  /** What the lines of a long source are selected by. */
  private Set<String> lineTerms() {
    Set<String> terms = new LinkedHashSet<>();
    terms.add(researched.security().getTickerSymbol());
    terms.add(researched.security().getName());
    addIsinTerms(terms, researched.security().getIsin());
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

  private static ResearchAnswer parse(ChatResponse response) throws TaskBackgroundException {
    String text = response.getResult().getOutput().getText();
    int start = text == null ? -1 : text.indexOf('{');
    int end = text == null ? -1 : text.lastIndexOf('}');
    if (start >= 0 && end > start) {
      try {
        return ANSWER_MAPPER.readValue(text.substring(start, end + 1), ResearchAnswer.class);
      } catch (JacksonException e) {
        log.info("The answer of the model is no valid result, finish reason {}: {}",
            response.getResult().getMetadata().getFinishReason(), e.getOriginalMessage());
      }
    }
    throw failed(FAILED_PROVIDER);
  }

  private Finding finding(Result result, String model) {
    List<ResearchAnswer.StepClaim> claims = result.steps() == null ? List.of() : result.steps();
    Verified verified = services.verifier().verify(researched.security(), researched.isinTarget(), claims, documents);
    SecurityActionResearchOutcome outcome = !verified.steps().isEmpty() ? SecurityActionResearchOutcome.ACTIONS
        : claims.isEmpty() && SecurityActionResearchOutcome.NO_ACTION.name().equals(result.outcome())
            ? SecurityActionResearchOutcome.NO_ACTION
            : SecurityActionResearchOutcome.UNCLEAR;
    return new Finding(verified.steps(),
        new SecurityActionResearch(outcome, SecurityActionHintService.now().withNano(0), model,
            documents.values().stream().map(SourceDocument::url).distinct().toList(), verified.dropped(),
            openPoints(result.openPoints())));
  }

  private static String openPoints(String text) {
    String clean = text == null ? "" : text.replaceAll("\\s+", " ").strip();
    return clean.isEmpty() ? null : clean.substring(0, Math.min(clean.length(), MAX_OPEN_POINTS));
  }
}
