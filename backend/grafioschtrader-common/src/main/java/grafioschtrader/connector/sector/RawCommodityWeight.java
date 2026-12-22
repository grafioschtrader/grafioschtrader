package grafioschtrader.connector.sector;

/**
 * Raw provider commodity group or individual commodity entry in the source's original weight unit.
 *
 * @param key    original provider label before normalisation
 * @param weight signed weight in the answer's {@link grafioschtrader.types.WeightUnit}
 */
public record RawCommodityWeight(String key, double weight) {
}
