package grafiosch.gnet.dataset;

/**
 * The answer of a provider together with the numbers the exchange log records.
 *
 * @param body        the answer
 * @param found       number of entries of the query that led to a result
 * @param transferred number of rows in the body
 */
public record GNetDatasetAnswer<R>(R body, int found, int transferred) {
}
