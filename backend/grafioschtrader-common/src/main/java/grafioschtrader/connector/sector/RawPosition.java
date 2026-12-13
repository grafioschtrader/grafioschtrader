package grafioschtrader.connector.sector;

/**
 * One source row before identity resolution. Asset class, sector and country retain the provider's spelling for mapping
 * and diagnostics; the country of an issuer's holdings file is the location of risk the fund manager assigns. The
 * weight is signed and still in the unit of the answer.
 */
public record RawPosition(String isin, String exchange, String ticker, String name, String country,
    String assetClassKey, String sectorKey, double weight) {
}
