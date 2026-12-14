package grafioschtrader.sector;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.entities.BondIssuer;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.types.CompanyKeyOrigin;

/**
 * Groups share classes of one company. For a US or Canadian ISIN the CUSIP issuer number, characters 3 to 8, is
 * proposed automatically, so Alphabet A (US02079K3059) and C (US02079K1079) join. An administrator can set a key of
 * their own or split a proposed group; a proposal never overwrites such a decision.
 */
public final class CompanyKeys {

  /** Length of the column; a 20 character LEI fits as well. */
  public static final int MAX_LENGTH = 20;
  private static final Pattern KEY = Pattern.compile("[A-Z0-9._-]{1," + MAX_LENGTH + "}");
  private static final Pattern SPACE = Pattern.compile("(?U)\\s+");
  private static final Pattern COUPON_OR_DATE = Pattern.compile("(?U)(?:^| )\\S*[\\d%]");

  private CompanyKeys() {
  }

  /** A validated North American ISIN takes precedence over the issuer part of a bond description. */
  public static String bondIssuerKey(String isin, String name) {
    String cusip = cusipIssuer(EquityIdentifiers.validIsin(isin));
    if (cusip != null) {
      return "C:" + cusip;
    }
    if (name == null) {
      return null;
    }
    String normalized = SPACE.matcher(name.toUpperCase(Locale.ROOT)).replaceAll(" ").strip();
    var suffix = COUPON_OR_DATE.matcher(normalized);
    if (suffix.find()) {
      normalized = normalized.substring(0, suffix.start()).stripTrailing();
    }
    if (normalized.isEmpty()) {
      return null;
    }
    // A digest avoids collisions between long names with the same prefix.
    int available = BondIssuer.KEY_LENGTH - "N:".length();
    if (normalized.codePointCount(0, normalized.length()) > available) {
      String suffixHash = "#" + SectorContentHash.sha256(normalized).toUpperCase(Locale.ROOT);
      normalized = normalized.substring(0, normalized.offsetByCodePoints(0, available - suffixHash.length()))
          + suffixHash;
    }
    return "N:" + normalized;
  }

  /** The automatic company grouping of a bond issuer, also used after withdrawing a manual decision. */
  public static String bondCompanyKey(String issuerKey) {
    return issuerKey.startsWith("C:") ? issuerKey.substring(2) : null;
  }

  /**
   * @param isin ISIN of an issue, may be null
   * @return the CUSIP issuer number of a US or CA ISIN, otherwise null
   */
  public static String cusipIssuer(String isin) {
    return isin != null && isin.length() == 12 && (isin.startsWith("US") || isin.startsWith("CA"))
        ? isin.substring(2, 8)
        : null;
  }

  /**
   * Applies the automatic proposal unless an administrator decided the grouping of the issue.
   *
   * @param issue issue whose ISIN may have changed
   * @return whether key or origin changed
   */
  public static boolean propose(EquityIssue issue) {
    CompanyKeyOrigin origin = issue.getCompanyKeyOrigin();
    if (origin != null && origin != CompanyKeyOrigin.CUSIP_ISSUER) {
      return false;
    }
    String key = cusipIssuer(issue.getIsin());
    CompanyKeyOrigin proposed = key == null ? null : CompanyKeyOrigin.CUSIP_ISSUER;
    if (Objects.equals(key, issue.getCompanyKey()) && origin == proposed) {
      return false;
    }
    issue.setCompanyKey(key);
    issue.setCompanyKeyOrigin(proposed);
    return true;
  }

  /**
   * @param key key entered by an administrator
   * @return the key in upper case, or null if it is blank, too long or contains other characters than letters, digits,
   *         dot, underscore and hyphen
   */
  public static String normalize(String key) {
    if (key == null) {
      return null;
    }
    String value = key.strip().toUpperCase(Locale.ROOT);
    return KEY.matcher(value).matches() ? value : null;
  }
}
