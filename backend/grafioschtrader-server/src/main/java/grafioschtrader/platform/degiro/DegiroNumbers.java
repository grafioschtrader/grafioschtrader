package grafioschtrader.platform.degiro;

/**
 * Reads the numbers of a DEGIRO file. Their format depends on the country of the customer and not on the settings of
 * the user, so it is taken from the file: every amount has two decimal places, which makes its third last character the
 * decimal separator.
 */
final class DegiroNumbers {

  /** A number inside a booking text. */
  static final String NUMBER = "\\d[\\d.,'’\\u00a0\\u202f]*";

  private static final String THOUSANDS = "['’\\s\\u00a0\\u202f]";
  private static final int DECIMALS = 2;

  private final char decimalSeparator;

  DegiroNumbers(char decimalSeparator) {
    this.decimalSeparator = decimalSeparator;
  }

  /**
   * Determines the decimal separator of an amount.
   *
   * @param amount text of an amount with two decimal places
   * @return point or comma, null when the text is no such amount
   */
  static Character decimalSeparatorOf(String amount) {
    int position = amount.length() - DECIMALS - 1;
    char c = position < 1 ? 0 : amount.charAt(position);
    return c == '.' || c == ',' ? c : null;
  }

  /**
   * Reads an amount with two decimal places.
   *
   * @param amount text of the amount
   * @return the amount in cents
   */
  long cents(String amount) {
    return Math.round(number(amount) * 100);
  }

  /**
   * Reads a number with any number of decimal places.
   *
   * @param text text of the number
   * @return the number
   * @throws NumberFormatException when the text is no number
   */
  double number(String text) {
    return Double.parseDouble(text.replaceAll(THOUSANDS, "").replace(decimalSeparator == '.' ? "," : ".", "")
        .replace(decimalSeparator, '.'));
  }
}
