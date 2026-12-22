package grafiosch.gnet.dataset;

import grafiosch.gnet.GNetGrantService;

/**
 * The stable reasons for which a dataset query fails. Those of the supplier travel in
 * {@code MessageEnvelope.errorMsgCode}; a consumer decides by them what need not be tried again, and never by a text.
 */
public final class GNetDatasetFailureCodes {

  /** The asked instance has no GTNet entry of its own. */
  public static final String NO_LOCAL_GTNET = "NO_LOCAL_GTNET";
  /** The query cannot be read, or carries a message id although it must not. */
  public static final String INVALID_PAYLOAD = "INVALID_PAYLOAD";
  /** The dataset is not registered or switched off. */
  public static final String UNKNOWN_DATASET = "UNKNOWN_DATASET";
  /** The dataset is known, but not in this version. */
  public static final String UNSUPPORTED_DATASET_VERSION = "UNSUPPORTED_DATASET_VERSION";
  /** The own exchange kind is closed. */
  public static final String NOT_ACCEPTING = "NOT_ACCEPTING";
  /** The peer has no accepted data exchange for the kind. */
  public static final String NO_GRANT = GNetGrantService.NO_GRANT;
  /** The peer has exceeded a limit too often. */
  public static final String REQUESTS_BLOCKED = "REQUESTS_BLOCKED";
  /** The query asks for more entries than the kind allows. */
  public static final String BATCH_LIMIT_EXCEEDED = "BATCH_LIMIT_EXCEEDED";
  /** The answer exceeds the size limit of the supplier or of the consumer. */
  public static final String RESPONSE_TOO_LARGE = "RESPONSE_TOO_LARGE";
  /** Raised by the inbound dispatch when the daily budget of the peer is used up. */
  public static final String DAILY_LIMIT_EXCEEDED = "DAILY_LIMIT_EXCEEDED";

  /** Local: the peer could not be reached. */
  public static final String UNREACHABLE = "UNREACHABLE";
  /** Local: the peer answered with an HTTP error. */
  public static final String HTTP_ERROR = "HTTP_ERROR";
  /** Local: an answer arrived that cannot be read or belongs to another question. */
  public static final String UNREADABLE_RESPONSE = "UNREADABLE_RESPONSE";
  /** Local: the run has used up its time, the query was not sent. */
  public static final String SESSION_EXPIRED = "SESSION_EXPIRED";

  private GNetDatasetFailureCodes() {
  }
}
