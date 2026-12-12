package grafioschtrader.connector.sector;

/**
 * One source row before identity resolution. Asset class and sector retain the provider's spelling for mapping and
 * diagnostics. The weight is signed and still in the unit of the answer.
 */
public record RawPosition(String isin, String exchange, String ticker, String name, String countryCode,
    String assetClassKey, String sectorKey, double weight) {
}
