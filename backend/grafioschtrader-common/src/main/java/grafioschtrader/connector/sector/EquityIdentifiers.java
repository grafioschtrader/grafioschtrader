package grafioschtrader.connector.sector;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import grafioschtrader.connector.sector.EquityIssueKey.Listing;
import grafioschtrader.validation.ISINValidator;

/** Common identity rules for the local equity index, issuer files, bond issuers and direct holdings. */
public final class EquityIdentifiers {

  private static final ISINValidator VALIDATOR = new ISINValidator();
  private static final Set<String> CODES = Locale.getISOCountries(Locale.IsoCountryCode.PART1_ALPHA2);
  private static final Map<String, String> COUNTRIES = countries();

  private EquityIdentifiers() {
  }

  /** Upper-case, validated ISIN or null. The bean validator also accepts absent input on optional fields. */
  public static String validIsin(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String isin = value.strip().toUpperCase(Locale.ROOT);
    return VALIDATOR.isValid(isin, null) ? isin : null;
  }

  /** Normalises share-class separators after the caller removed any source-specific exchange suffix. */
  public static Listing listing(String mic, String ticker) {
    if (mic == null || ticker == null) {
      return null;
    }
    String market = mic.strip().toUpperCase(Locale.ROOT);
    String symbol = ticker.strip().toUpperCase(Locale.ROOT).replace('-', '.').replace('/', '.');
    return market.length() == 4 && !symbol.isEmpty() && symbol.length() <= 30 && !symbol.equals(".")
        ? new Listing(market, symbol)
        : null;
  }

  /**
   * Resolves a country by the JDK alone: an ISO 3166 alpha-2 or alpha-3 code, or the English name {@link Locale} gives,
   * ignoring case. Other spellings of a provider, such as "Turkey" for the JDK's "Türkiye", are not guessed here; they
   * are mapped by the administrator in provider_value_map.
   *
   * @param value country code or English name, null or blank for none
   * @return ISO 3166 alpha-2 code, or null for a name the JDK does not know
   */
  public static String countryCode(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String code = value.strip().toUpperCase(Locale.ROOT);
    return code.length() == 2 && CODES.contains(code) ? code : COUNTRIES.get(code);
  }

  /** Upper-case English names and alpha-3 codes of the JDK to their alpha-2 code. */
  private static Map<String, String> countries() {
    Map<String, String> result = new HashMap<>();
    for (String code : CODES) {
      Locale country = Locale.of("", code);
      result.putIfAbsent(country.getDisplayCountry(Locale.ENGLISH).toUpperCase(Locale.ROOT), code);
      result.putIfAbsent(country.getISO3Country(), code);
    }
    return Map.copyOf(result);
  }
}
