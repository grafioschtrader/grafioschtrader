package grafioschtrader.connector.securitysearch;

import java.util.Locale;

/**
 * Compares the names of indices across providers. An index has no common symbol - the NASDAQ Composite is {@code COMP}
 * at the exchange, {@code ^IXIC} at Yahoo and {@code $COMPX} at Boursorama - but its name differs only in spelling:
 * {@code NASDAQ-100} against {@code NASDAQ 100 INDEX}. Case, punctuation and a trailing "Index" are therefore ignored.
 * Everything else counts, because variants such as {@code NASDAQ Composite Total Return} are indices of their own.
 */
public final class IndexName {

  private static final String INDEX_SUFFIX = "INDEX";

  private IndexName() {
  }

  /**
   * Reduces a name to the part that identifies the index.
   *
   * @param name name of an index, may be null
   * @return the comparable form, or null when the name is missing or holds neither letter nor digit
   */
  public static String key(String name) {
    if (name == null) {
      return null;
    }
    String key = name.toUpperCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    if (key.endsWith(INDEX_SUFFIX) && key.length() > INDEX_SUFFIX.length()) {
      key = key.substring(0, key.length() - INDEX_SUFFIX.length());
    }
    return key.isEmpty() ? null : key;
  }

  /**
   * Tells whether two names denote the same index.
   *
   * @param a name of an index, may be null
   * @param b name of an index, may be null
   * @return true when both are set and equal in their comparable form
   */
  public static boolean same(String a, String b) {
    String key = key(a);
    return key != null && key.equals(key(b));
  }
}
