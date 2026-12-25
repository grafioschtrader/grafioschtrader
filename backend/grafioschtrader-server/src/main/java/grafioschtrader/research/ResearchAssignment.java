package grafioschtrader.research;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.ai.chat.prompt.Prompt;

import grafioschtrader.entities.Security;
import grafioschtrader.research.SecurityActionWebSearch.Hit;
import grafioschtrader.types.AIRequestPurpose;

/**
 * What a {@link WebResearchRun} looks for: the case with its question to the model and the check of the answer.
 *
 * @param <A> type of the model's answer
 * @param <F> type of the finding
 */
public interface ResearchAssignment<A, F> {

  /** @return the instrument of the case */
  Security security();

  /** @return names the case in the log */
  String label();

  /** @return purpose the model calls are counted and logged for */
  AIRequestPurpose purpose();

  /** @return true as long as the case is the one the run has started for */
  boolean isUnchanged();

  /** @return message key of the failure when the case has changed */
  String changedKey();

  /** @return the first search text */
  String firstQuery();

  /**
   * Documents that are known without a search. They are read before the first one.
   *
   * @param reader reads the pages that may link to them
   * @return the documents, empty when the case has none
   */
  default List<Hit> knownDocuments(SourceReader reader) {
    return List.of();
  }

  /**
   * A further search for a case the model could not explain, made once as long as searches and rounds are left.
   *
   * @return the search text, empty when the case has no other one
   */
  default Optional<String> secondQuery() {
    return Optional.empty();
  }

  /** @return true when the finding explains nothing, so that {@link #secondQuery()} is worth a try */
  default boolean isUnexplained(F finding) {
    return false;
  }

  /**
   * A search that follows from what the sources say, with a sentence that tells the model why it was made.
   *
   * @param query the search text
   * @param note  the sentence for the model
   */
  record FollowUp(String query, String note) {
  }

  /**
   * A search the sources read so far suggest. It is made once, without a request of the model.
   *
   * @param documents the sources that were read
   * @return the search, empty as long as nothing suggests one
   */
  default Optional<FollowUp> followUp(Collection<SourceDocument> documents) {
    return Optional.empty();
  }

  /** @return the ISINs the case names, which the model may search for */
  Collection<String> knownIsins();

  /** @return ticker symbols besides the one of the instrument that the case names and the model may search for */
  default Collection<String> knownSymbols() {
    return List.of();
  }

  /**
   * The words of a further search that describe what happened.
   *
   * @param event the search term the model has chosen, may be null or unknown
   * @return the words, those of a default term for an unknown one
   */
  String eventText(String event);

  /** @return identifiers and names that select the lines of a long source, without null */
  Set<String> lineTerms();

  /**
   * Builds the messages of a round.
   *
   * @param material  what the run has collected so far
   * @param lastRound true when the model has to give the result
   * @return the messages
   */
  Prompt prompt(ResearchMaterial material, boolean lastRound);

  /** @return the type the answer is read as */
  Class<A> answerType();

  /**
   * The request in an answer.
   *
   * @param answer the answer of the model
   * @return the request, null when the answer contains none
   */
  ResearchRequest requestOf(A answer);

  /**
   * Checks the result in an answer against the sources.
   *
   * @param answer    the answer of the model
   * @param documents the sources that were read, by their id
   * @param model     provider and model that gave the answer
   * @return the finding, empty when the answer contains no result
   */
  Optional<F> finding(A answer, Map<String, SourceDocument> documents, String model);
}
