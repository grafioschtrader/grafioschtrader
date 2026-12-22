package grafioschtrader.connector.instrument;

import java.io.IOException;

/**
 * A data provider answered the request for an ISIN with a permanent redirect to another one, because the instrument got
 * a new ISIN. The redirect is not followed: the instrument keeps its old ISIN in GT until an administrator records the
 * security action.
 */
public class IsinRedirectException extends IOException {

  private static final long serialVersionUID = 1L;

  private final String isinOld;
  private final String isinTarget;
  private final int httpStatus;

  public IsinRedirectException(String message, String isinOld, String isinTarget, int httpStatus) {
    super(message);
    this.isinOld = isinOld;
    this.isinTarget = isinTarget;
    this.httpStatus = httpStatus;
  }

  /** @return the requested ISIN */
  public String getIsinOld() {
    return isinOld;
  }

  /** @return the ISIN the provider redirects to; intermediate ISINs may have been skipped */
  public String getIsinTarget() {
    return isinTarget;
  }

  public int getHttpStatus() {
    return httpStatus;
  }
}
