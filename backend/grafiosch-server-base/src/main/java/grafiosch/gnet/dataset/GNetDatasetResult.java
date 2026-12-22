package grafiosch.gnet.dataset;

/**
 * The outcome of one dataset query. An empty answer is a success; a failure says nothing about the data and must never
 * lead to the deletion of an earlier answer.
 *
 * @param <M> the model of the consumer
 */
public sealed interface GNetDatasetResult<M> {

  /** How far a failure reaches within the run that saw it. */
  enum Scope {
    /** The peer does not answer anything at present. */
    PEER,
    /** The peer does not answer datasets of this exchange kind. */
    KIND,
    /** The peer does not answer this dataset. */
    DATASET,
    /** The answer was too large; fewer entries may succeed. */
    SIZE,
    /** Only this query failed. */
    QUERY
  }

  /**
   * The peer answered.
   *
   * @param model the converted answer
   */
  record Success<M>(M model) implements GNetDatasetResult<M> {
  }

  /**
   * The peer refused, or nothing usable came back.
   *
   * @param scope what need not be tried again in this run
   * @param code  one of {@link GNetDatasetFailureCodes}, or an unknown code of a newer peer; never a text to be parsed
   */
  record Failure<M>(Scope scope, String code) implements GNetDatasetResult<M> {
  }
}
