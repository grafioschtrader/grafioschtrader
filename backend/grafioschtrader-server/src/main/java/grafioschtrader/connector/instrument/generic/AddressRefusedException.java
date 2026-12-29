package grafioschtrader.connector.instrument.generic;

/**
 * A generic connector may not call an address: it is not a public http or https URL, a redirect leads to such an
 * address, or the API key would reach another host than the one it was entered for.
 */
public class AddressRefusedException extends IllegalArgumentException {

  private static final long serialVersionUID = 1L;

  public AddressRefusedException(String message) {
    super(message);
  }
}
