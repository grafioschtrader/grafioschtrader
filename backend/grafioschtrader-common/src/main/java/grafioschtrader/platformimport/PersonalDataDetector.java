package grafioschtrader.platformimport;

import java.math.BigInteger;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds data of a person that was left in a template by mistake. A template is visible to all users. Names and
 * addresses cannot be told from other text, so only an email address and a valid IBAN are recognized.
 */
final class PersonalDataDetector {

  private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+");

  /** Written without spaces or in groups of four. */
  private static final Pattern IBAN = Pattern
      .compile("\\b[A-Z]{2}\\d{2}(?:[A-Z0-9]{11,30}|(?: [A-Z0-9]{4}){2,7}(?: [A-Z0-9]{1,3})?)\\b");

  private static final BigInteger IBAN_MODULUS = BigInteger.valueOf(97);

  private PersonalDataDetector() {
  }

  static boolean containsPersonalData(String line) {
    if (EMAIL.matcher(line).find()) {
      return true;
    }
    Matcher matcher = IBAN.matcher(line);
    while (matcher.find()) {
      if (hasValidCheckDigits(matcher.group().replace(" ", ""))) {
        return true;
      }
    }
    return false;
  }

  /** The country and check digits move to the end, letters become the numbers 10 to 35, and the rest is 1. */
  private static boolean hasValidCheckDigits(String iban) {
    StringBuilder digits = new StringBuilder();
    (iban.substring(4) + iban.substring(0, 4)).toUpperCase(Locale.ROOT).chars()
        .forEach(c -> digits.append(Character.digit(c, 36)));
    return new BigInteger(digits.toString()).mod(IBAN_MODULUS).intValue() == 1;
  }
}
