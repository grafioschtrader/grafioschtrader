package grafioschtrader.research;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.validator.routines.checkdigit.CUSIPCheckDigit;
import org.apache.commons.validator.routines.checkdigit.CheckDigitException;
import org.apache.commons.validator.routines.checkdigit.ISINCheckDigit;

import grafioschtrader.validation.ISINValidator;

/**
 * Finds ISINs and CUSIPs in a text. Both name a security by the same nine characters, the national number, which an
 * ISIN carries at the positions 3 to 11. Two identifiers with the same national number therefore count as one.
 */
public final class SecurityIdentifiers {

  private static final Pattern ISIN = Pattern.compile("(?<![A-Za-z0-9])[A-Z]{2}[A-Z0-9]{9}[0-9](?![A-Za-z0-9])");
  private static final Pattern CUSIP = Pattern
      .compile("(?<![A-Za-z0-9])(?:[0-9A-Z]{9}|[0-9]{3}[0-9A-Z]{3}[ -][0-9A-Z]{2}[ -]?[0-9])(?![A-Za-z0-9])");
  /** An ISIN as a model states it; its check digit is not used and may be missing or wrong. */
  private static final Pattern STATED_ISIN = Pattern.compile("[A-Z]{2}[A-Z0-9]{9}[A-Z0-9]?");
  private static final Set<String> CUSIP_COUNTRIES = Set.of("US", "CA");

  private SecurityIdentifiers() {
  }

  /**
   * An identifier in a text.
   *
   * @param isin     the ISIN, null when the text states a CUSIP
   * @param national the national number, for a CUSIP the CUSIP itself
   * @param start    position in the text
   */
  public record Found(String isin, String national, int start) {
  }

  /** Finds every valid ISIN and CUSIP of a text. */
  public static List<Found> find(String text) {
    List<Found> found = new ArrayList<>();
    Matcher isins = ISIN.matcher(text);
    while (isins.find()) {
      if (new ISINValidator().isValid(isins.group(), null)) {
        found.add(new Found(isins.group(), nationalOf(isins.group()), isins.start()));
      }
    }
    Matcher cusips = CUSIP.matcher(text);
    while (cusips.find()) {
      String cusip = cusips.group().replaceAll("[ -]", "");
      if (isCusip(cusip)) {
        found.add(new Found(null, cusip, cusips.start()));
      }
    }
    return found;
  }

  /** The national numbers of every valid ISIN and CUSIP of a text. */
  public static Set<String> nationalNumbers(String text) {
    return find(text).stream().map(Found::national).collect(Collectors.toSet());
  }

  /**
   * The national number of an identifier a model has stated.
   *
   * @param stated an ISIN, whose check digit is ignored, or a CUSIP
   * @return the national number, empty when it is neither
   */
  public static Optional<String> nationalOfStated(String stated) {
    String id = stated == null ? "" : stated.replaceAll("[\\s-]", "");
    if (isCusip(id)) {
      return Optional.of(id);
    }
    return STATED_ISIN.matcher(id).matches() ? Optional.of(nationalOf(id)) : Optional.empty();
  }

  /** The national number of an ISIN. */
  public static String nationalOf(String isin) {
    return isin.substring(2, 11);
  }

  /** The CUSIP of a security of the United States or Canada, empty for every other ISIN. */
  public static Optional<String> cusipOf(String isin) {
    return isin != null && isin.length() == 12 && CUSIP_COUNTRIES.contains(isin.substring(0, 2))
        ? Optional.of(nationalOf(isin))
        : Optional.empty();
  }

  /**
   * The ISIN of a national number as a text proves it. A text that names only the CUSIP does not state the country, so
   * that of the old security is taken. A CUSIP that starts with a letter belongs to a foreign issuer, whose country is
   * unknown.
   *
   * @param national the national number
   * @param text     the text that has to name it
   * @param isinOld  ISIN of the old security
   * @return the ISIN, empty when the text does not name the security or its country is unknown
   */
  public static Optional<String> resolve(String national, String text, String isinOld) {
    List<Found> named = find(text).stream().filter(found -> found.national().equals(national)).toList();
    Optional<String> isin = named.stream().map(Found::isin).filter(found -> found != null).findFirst();
    if (isin.isPresent() || named.isEmpty() || cusipOf(isinOld).isEmpty() || !Character.isDigit(national.charAt(0))) {
      return isin;
    }
    try {
      String base = isinOld.substring(0, 2) + national;
      return Optional.of(base + new ISINCheckDigit().calculate(base));
    } catch (CheckDigitException _) {
      return Optional.empty();
    }
  }

  /**
   * The ISIN of a CUSIP whose country is known from another security of the same issuer.
   *
   * @param cusip the CUSIP
   * @param isin  ISIN of the other security
   * @return the ISIN with its check digit
   */
  public static String isinOfSameCountry(String cusip, String isin) {
    String base = isin.substring(0, 2) + cusip;
    try {
      return base + new ISINCheckDigit().calculate(base);
    } catch (CheckDigitException e) {
      throw new IllegalArgumentException("No ISIN can be made of " + base, e);
    }
  }

  /** @return true for nine characters with the check digit of a CUSIP */
  public static boolean isCusip(String text) {
    return text.length() == 9 && new CUSIPCheckDigit().isValid(text);
  }
}
