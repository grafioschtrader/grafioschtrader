package grafioschtrader.connector.sector;

/**
 * One commodity futures position reported by a futures-based commodity fund, keyed by its expiry-independent contract
 * name.
 *
 * @param key    contract name such as {@code ICE Brent Crude Oil Future}
 * @param weight signed weight in the answer's {@link grafioschtrader.types.WeightUnit}
 */
public record RawCommodityPosition(String key, double weight) {
}
