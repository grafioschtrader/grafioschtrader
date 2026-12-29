package grafioschtrader.connector.instrument.generic;

import java.io.IOException;

/** The response of a data provider is larger than a generic connector reads. Asking again would not change that. */
public class BodyTooLargeException extends IOException {

  private static final long serialVersionUID = 1L;

  public BodyTooLargeException(long maxBodyBytes) {
    super("Response larger than " + maxBodyBytes + " bytes");
  }
}
