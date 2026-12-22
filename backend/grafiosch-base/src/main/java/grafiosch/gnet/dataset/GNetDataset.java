package grafiosch.gnet.dataset;

import java.util.regex.Pattern;

import grafiosch.gnet.IExchangeKindType;

/**
 * The contract of one dataset: a named, versioned question with a typed answer. There is one constant per dataset,
 * shared by the supplier and the consumer, so that both sides cannot disagree about the types or the exchange kind.
 *
 * <p>
 * Name and version together identify the contract. An additional optional property does not change the version, because
 * the receiver ignores what it does not know. A changed meaning, a removed property or a new mandatory property is a
 * new version.
 * </p>
 *
 * @param name         the name on the wire, see {@link #isValidName(String)}
 * @param version      the positive version of the contract
 * @param kind         the exchange kind an administrator opens and grants for this dataset
 * @param queryType    the record the question is read into
 * @param responseType the record the answer is read into
 */
public record GNetDataset<Q, R>(String name, int version, IExchangeKindType kind, Class<Q> queryType,
    Class<R> responseType) {

  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{1,39}");

  /**
   * Whether a text can be the name of a dataset.
   *
   * @param name the text to check, may be null
   * @return true for a lower case name of 2 to 40 characters made of letters, digits and hyphens
   */
  public static boolean isValidName(String name) {
    return name != null && NAME.matcher(name).matches();
  }
}
