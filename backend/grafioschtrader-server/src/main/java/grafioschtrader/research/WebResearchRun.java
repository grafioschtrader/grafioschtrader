package grafioschtrader.research;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
import grafioschtrader.entities.Security;
import grafioschtrader.research.ResearchAssignment.FollowUp;
import grafioschtrader.research.ResearchRequest.SearchRequest;
import grafioschtrader.research.SecurityActionWebSearch.Hit;
import grafioschtrader.udffill.ai.AIChatModelProvider;
import grafioschtrader.udffill.ai.AIChatModelProvider.AIChatResult;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * One research in the web. It alternates between collecting sources and asking the model, within fixed limits. Nothing
 * is stored before the final answer, and no database transaction is open while the web or a model is asked. What is
 * asked and how the answer is checked comes from the {@link ResearchAssignment}.
 *
 * @param <A> type of the model's answer
 * @param <F> type of the finding
 */
public final class WebResearchRun<A, F> {

  public static final int MAX_SEARCHES = 3;
  public static final int MAX_FETCHES = 6;
  public static final int MAX_ROUNDS = 3;
  /** Sources read after a search without being asked, and sources a request may name. */
  static final int SOURCES_PER_STEP = 2;

  static final String FAILED_BUDGET = "gt.security.action.research.budget";
  static final String FAILED_PROVIDER = "gt.security.action.research.provider";
  static final String FAILED_SEARCH = "gt.security.action.research.search";
  static final String FAILED_TIME = "gt.security.action.research.time";

  private static final int MAX_OPEN_POINTS = 300;
  private static final int MAX_EXPLANATION = 1500;
  private static final int MAX_IDENTIFIERS = 4;
  private static final int MAX_IDENTIFIER_LENGTH = 80;

  private static final Logger log = LoggerFactory.getLogger(WebResearchRun.class);

  /** Tolerates additional fields and a single line number in place of a pair; anything else has to fit. */
  private static final JsonMapper ANSWER_MAPPER = JsonMapper.builder()
      .enable(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
      .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  /** The services a run needs. */
  public record Services(SecurityActionWebSearch webSearch, SecurityActionSearchGate searchGate,
      SourceReader sourceReader, AIChatModelProvider models) {
  }

  private final Services services;
  private final ResearchAssignment<A, F> assignment;
  private final User user;
  private final long deadline;

  private final Map<String, Hit> hits = new LinkedHashMap<>();
  private final Map<String, SourceDocument> documents = new LinkedHashMap<>();
  private final Set<String> attempted = new HashSet<>();
  /** National numbers named by the case and the sources read. */
  private final Set<String> knownNumbers = new LinkedHashSet<>();
  private int searches;
  private boolean followedUp;

  /**
   * @param user      the administrator the searches and model calls are counted for
   * @param available time the task has left
   */
  public WebResearchRun(Services services, ResearchAssignment<A, F> assignment, User user, Duration available) {
    this.services = services;
    this.assignment = assignment;
    this.user = user;
    deadline = System.nanoTime() + available.toNanos();
    assignment.knownIsins().forEach(isin -> SecurityIdentifiers.nationalOfStated(isin).ifPresent(knownNumbers::add));
  }

  /**
   * Researches the case.
   *
   * @return the finding
   * @throws TaskBackgroundException with the message key of the cause when the run ends without a result
   * @throws TaskInterruptException  when the thread is interrupted
   */
  public F execute() throws TaskBackgroundException {
    requireRunnable();
    addAndRead(assignment.knownDocuments(services.sourceReader()));
    search(assignment.firstQuery());
    String note = followUp("");
    boolean searchedAgain = false;
    for (int round = 1; round <= MAX_ROUNDS; round++) {
      boolean lastRound = round == MAX_ROUNDS;
      AIChatResult chat = ask(note, lastRound);
      A answer = parse(chat.response());
      Optional<F> finding = assignment.finding(answer, documents, chat.choice().label());
      if (finding.isPresent()) {
        if (lastRound || searchedAgain || !assignment.isUnexplained(finding.get()) || !searchAgain()) {
          return finding.get();
        }
        searchedAgain = true;
        note = followUp("Your result explained nothing, so another search was made by the name of the instrument.");
        continue;
      }
      ResearchRequest request = assignment.requestOf(answer);
      if (request == null || lastRound) {
        throw failed(FAILED_PROVIDER);
      }
      note = followUp(fulfil(request));
    }
    throw failed(FAILED_PROVIDER);
  }

  // ---- limits

  /** Precedes every search, fetch and model round. */
  private void requireRunnable() throws TaskBackgroundException {
    requireNotInterrupted();
    if (!assignment.isUnchanged()) {
      throw failed(assignment.changedKey());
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

  /**
   * The search terms of an ISIN.
   *
   * @param isin the ISIN, may be null
   * @return the ISIN and its CUSIP, as far as there are any
   */
  public static List<String> isinTerms(String isin) {
    List<String> terms = new ArrayList<>();
    addText(terms, isin);
    SecurityIdentifiers.cusipOf(isin).ifPresent(terms::add);
    return terms;
  }

  /**
   * What the lines of a long source are selected by.
   *
   * @param security the instrument, of which ticker and name count
   * @param isins    the ISINs of the case, null elements are ignored
   * @return the terms, without null
   */
  public static Set<String> lineTerms(Security security, Collection<String> isins) {
    Set<String> terms = new LinkedHashSet<>();
    terms.add(security.getTickerSymbol());
    terms.add(security.getName());
    isins.stream().filter(Objects::nonNull).forEach(isin -> {
      terms.add(isin);
      terms.add(SecurityIdentifiers.nationalOf(isin));
    });
    terms.remove(null);
    return terms;
  }

  /** Adds a search term unless it is empty. */
  public static void addText(List<String> terms, String text) {
    if (text != null && !text.isBlank()) {
      terms.add(text.strip());
    }
  }

  /** Makes the second search of the case. Without new results the finding so far is final, also when it fails. */
  private boolean searchAgain() {
    Optional<String> query = searches < MAX_SEARCHES ? assignment.secondQuery() : Optional.empty();
    if (query.isEmpty()) {
      return false;
    }
    int before = documents.size();
    try {
      search(query.get());
    } catch (TaskBackgroundException e) {
      log.info("No second search for {}: {}", assignment.label(), e.getMessage());
      return false;
    }
    return documents.size() > before;
  }

  /**
   * Makes the search the sources suggest, once. The research goes on without its results when it fails.
   *
   * @param note what the model is told so far
   * @return the note, with the reason of the search when it was made
   */
  private String followUp(String note) {
    Optional<FollowUp> followUp = followedUp || searches >= MAX_SEARCHES ? Optional.empty()
        : assignment.followUp(documents.values());
    if (followUp.isEmpty()) {
      return note;
    }
    followedUp = true;
    try {
      search(followUp.get().query());
      return (note + " " + followUp.get().note()).strip();
    } catch (TaskBackgroundException e) {
      log.info("No follow-up search for {}: {}", assignment.label(), e.getMessage());
      return note;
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
      log.warn("The search for {} failed: {}", assignment.label(), e.getMessage());
      throw failed(FAILED_SEARCH);
    } catch (InterruptedException e) {
      throw new TaskInterruptException(e);
    }
    addAndRead(found);
  }

  private void addAndRead(List<Hit> found) throws TaskBackgroundException {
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
  private String fulfil(ResearchRequest request) throws TaskBackgroundException {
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
    return terms.isEmpty() ? Optional.empty()
        : Optional.of(String.join(" ", terms) + " " + assignment.eventText(request.event()));
  }

  private boolean isKnown(String identifier) {
    if (identifier.isEmpty() || identifier.length() > MAX_IDENTIFIER_LENGTH) {
      return false;
    }
    Optional<String> national = SecurityIdentifiers.nationalOfStated(identifier);
    if (national.isPresent()) {
      return knownNumbers.contains(national.get());
    }
    Security security = assignment.security();
    return identifier.equalsIgnoreCase(security.getTickerSymbol()) || identifier.equalsIgnoreCase(security.getName())
        || assignment.knownSymbols().stream().anyMatch(identifier::equalsIgnoreCase) || documents.values().stream()
            .anyMatch(document -> QuotationMatcher.word(document.fullText(), identifier).isPresent());
  }

  // ---- model

  private AIChatResult ask(String note, boolean lastRound) throws TaskBackgroundException {
    requireRunnable();
    int providers = services.models().getProviders(user, assignment.purpose()).size();
    if (deadline - System.nanoTime() < AIChatModelProvider.CALL_TIMEOUT.multipliedBy(providers).toNanos()) {
      throw failed(FAILED_TIME);
    }
    Set<String> failed = new HashSet<>(attempted);
    failed.removeAll(documents.keySet());
    var material = new ResearchMaterial(hits, documents, failed, assignment.lineTerms(), note);
    try {
      return services.models().call(assignment.prompt(material, lastRound), user, assignment.purpose());
    } catch (LimitEntityTransactionException _) {
      throw failed(FAILED_BUDGET);
    } catch (DataViolationException e) {
      requireNotInterrupted();
      String key = e.getDataViolation().getFirst().getMessageKey();
      log.warn("No model answered for {}: {}", assignment.label(), key);
      throw failed("gt.ai.tenant.limit.exhausted".equals(key) ? FAILED_BUDGET : FAILED_PROVIDER);
    }
  }

  private A parse(ChatResponse response) throws TaskBackgroundException {
    String text = response.getResult().getOutput().getText();
    int start = text == null ? -1 : text.indexOf('{');
    int end = text == null ? -1 : text.lastIndexOf('}');
    if (start >= 0 && end > start) {
      try {
        return ANSWER_MAPPER.readValue(text.substring(start, end + 1), assignment.answerType());
      } catch (JacksonException e) {
        log.info("The answer of the model is no valid result, finish reason {}: {}",
            response.getResult().getMetadata().getFinishReason(), e.getOriginalMessage());
      }
    }
    throw failed(FAILED_PROVIDER);
  }

  /**
   * Shortens the open points of a model to one line of limited length.
   *
   * @param text the text of the model, may be null
   * @return the text, null when it is empty
   */
  public static String openPoints(String text) {
    return shorten(text, MAX_OPEN_POINTS);
  }

  /**
   * Shortens the explanation of a model to one paragraph of limited length.
   *
   * @param text the text of the model, may be null
   * @return the text, null when it is empty
   */
  public static String explanation(String text) {
    return shorten(text, MAX_EXPLANATION);
  }

  private static String shorten(String text, int length) {
    String clean = text == null ? "" : text.replaceAll("\\s+", " ").strip();
    return clean.isEmpty() ? null : clean.substring(0, Math.min(clean.length(), length));
  }
}
