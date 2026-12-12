package grafioschtrader.connector.sector;

/** One signed sector weight in the source unit. The same key can have different meanings in different datasets. */
public record RawSectorWeight(String dataset, String providerKey, double weight) {
}
