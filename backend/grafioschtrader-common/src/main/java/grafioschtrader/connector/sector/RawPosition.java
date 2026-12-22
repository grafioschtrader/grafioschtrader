package grafioschtrader.connector.sector;

/**
 * One source row before identity resolution. Asset class, sector and country retain the provider's spelling for mapping
 * and diagnostics; the country of an issuer's holdings file is the location of risk the fund manager assigns. The
 * weight is signed and still in the unit of the answer. Currency is an upper-case ISO 4217 denomination code when
 * supplied by the source, otherwise null.
 */
public record RawPosition(String isin, String exchange, String ticker, String name, String country,
    String assetClassKey, String sectorKey, double weight, String currency) {

  /** Bound the display name to the destination column without shortening the input used for identification. */
  public String displayName(int maxLength) {
    return name != null && name.codePointCount(0, name.length()) > maxLength
        ? name.substring(0, name.offsetByCodePoints(0, maxLength))
        : name;
  }
}
