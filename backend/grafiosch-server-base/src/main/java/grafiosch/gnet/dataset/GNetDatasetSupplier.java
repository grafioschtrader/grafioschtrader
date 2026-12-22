package grafiosch.gnet.dataset;

import grafiosch.entities.GNet;

/**
 * A peer that can be asked now, together with the reader of the highest version both sides support.
 *
 * @param peer   the peer as it was stored when the suppliers were determined
 * @param reader the version to ask it with
 */
public record GNetDatasetSupplier<I, M>(GNet peer, GNetDatasetReader<I, M, ?, ?> reader) {
}
