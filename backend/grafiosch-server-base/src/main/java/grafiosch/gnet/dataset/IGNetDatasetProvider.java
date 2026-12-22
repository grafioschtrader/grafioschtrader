package grafiosch.gnet.dataset;

/**
 * Answers one dataset. Every bean of this type is registered at startup, announced to the peers and served by the one
 * dataset handler, which has already checked the accept flag, the grant and the limits before it asks the provider.
 *
 * <p>
 * A provider sees the query only, not the peer. The answer can therefore not depend on who asks, and a provider cannot
 * bypass a check. The number of entries does not bound the size of an answer, so every provider keeps to a maximum
 * number of rows per entry while it reads.
 * </p>
 *
 * @param <Q> the type of the question
 * @param <R> the type of the answer
 */
public interface IGNetDatasetProvider<Q, R> {

  /** @return the contract this provider answers */
  GNetDataset<Q, R> dataset();

  /**
   * False while a deployment switch turns the feature off. The announcement is written at startup and with each save of
   * the own entry; the handler asks again for every query.
   *
   * @return true when the dataset is announced and answered
   */
  default boolean isAvailable() {
    return true;
  }

  /**
   * The number of entries the query asks for, which is compared with the limit of the exchange kind.
   *
   * @param query the question of the peer
   * @return the number of entries
   */
  int entryCount(Q query);

  /**
   * Answers the question. Runs in a read-only transaction, so an answer assembled from several tables describes one
   * state.
   *
   * @param query the question of the peer
   * @return the answer with its counts
   */
  GNetDatasetAnswer<R> answer(Q query);
}
