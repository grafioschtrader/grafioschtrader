package grafioschtrader.connector.instrument.generic;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import grafioschtrader.dto.SecurityBaseDataDto;
import grafioschtrader.validation.ISINValidator;

/**
 * Rule of a generic connector endpoint that builds the URL extension of a security from the master data the security
 * lookup found, e.g. {@code {ticker}.GTX} for gettex or {@code {isin}} for BX Swiss. Validation on save and derivation
 * in the lookup use the same placeholder list, so a rule that can be saved can also be applied.
 *
 * <p>
 * Placeholders are {@code {isin}}, {@code {ticker}}, {@code {currency}}, {@code {mic}} and {@code {valorCH}}; letters,
 * digits and the characters {@code . _ ~ : = ^ -} are copied. Characters with a meaning in a URL ({@code / ? # & %}),
 * blanks and any other brace are not allowed, so that a derived extension cannot change the structure of the request
 * URL.
 * </p>
 */
public final class GenericUrlExtensionTemplate {

  private static final Pattern VALID = Pattern
      .compile("^(?:[A-Za-z0-9._~:=^-]|\\{(?:isin|ticker|currency|mic|valorCH)\\})+$");
  private static final Pattern PLACEHOLDER = Pattern.compile("\\{(isin|ticker|currency|mic|valorCH)\\}");

  private GenericUrlExtensionTemplate() {
  }

  /**
   * Tells whether a rule consists only of allowed characters and placeholders and contains at least one placeholder.
   *
   * @param template the rule, may be null
   * @return true when the rule can be saved and applied
   */
  public static boolean isValid(String template) {
    return template != null && VALID.matcher(template).matches() && PLACEHOLDER.matcher(template).find();
  }

  /**
   * Builds the URL extension by replacing every placeholder with the stripped value of the master data. The result is
   * not checked against the URL pattern of the connector; the probe of the lookup does that.
   *
   * @param template the rule of the endpoint
   * @param baseData master data of a listing
   * @return the extension, or empty when the rule is invalid or a value of a placeholder it contains is missing or
   *         blank
   */
  public static Optional<String> apply(String template, SecurityBaseDataDto baseData) {
    if (!isValid(template)) {
      return Optional.empty();
    }
    Matcher matcher = PLACEHOLDER.matcher(template);
    StringBuilder result = new StringBuilder();
    while (matcher.find()) {
      String value = valueOf(matcher.group(1), baseData);
      if (value == null) {
        return Optional.empty();
      }
      matcher.appendReplacement(result, Matcher.quoteReplacement(value));
    }
    matcher.appendTail(result);
    return Optional.of(result.toString());
  }

  /** Swiss national number without the ISIN check digit and leading zeros. */
  static String swissValor(String isin) {
    if (isin == null || !isin.matches("CH[0-9]{10}") || !new ISINValidator().isValid(isin, null)) {
      return null;
    }
    String valor = isin.substring(2, 11).replaceFirst("^0+", "");
    return valor.isEmpty() ? null : valor;
  }

  private static String valueOf(String placeholder, SecurityBaseDataDto baseData) {
    String value = switch (placeholder) {
    case "isin" -> baseData.isin();
    case "valorCH" -> swissValor(baseData.isin());
    case "ticker" -> baseData.tickerSymbol();
    case "currency" -> baseData.currency();
    case "mic" -> baseData.mic();
    default -> null;
    };
    return value == null || value.isBlank() ? null : value.strip();
  }
}
