package grafiosch.gnet.dataset;

import java.util.function.Function;

/**
 * One version of a dataset a consumer can read: how to build its question and how to read its answer. Every version has
 * payload types of its own and is converted into the one model the consumer works with.
 *
 * @param dataset the contract this reader speaks
 * @param toQuery builds the question of this version from the input of the consumer
 * @param toModel converts the answer of this version into the model of the consumer
 * @param <I>     what the consumer wants to know
 * @param <M>     what the consumer works with
 */
public record GNetDatasetReader<I, M, Q, R>(GNetDataset<Q, R> dataset, Function<I, Q> toQuery, Function<R, M> toModel) {
}
