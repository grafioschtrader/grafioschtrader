package grafiosch.webpush;

/** Result of one push request to one device, derived from the HTTP status of the push service. */
public enum WebPushOutcome {
  /** {@code 201}, {@code 202}: the push service accepted the message; that is not proof that the device showed it. */
  ACCEPTED,
  /** {@code 404}, {@code 410}: the subscription no longer exists and its row is deleted. */
  GONE,
  /** Redirects, client errors and unknown statuses: the request will not succeed by repeating it. */
  REJECTED,
  /** {@code 429}, {@code 5xx}, timeout or I/O error: the push service may accept the message later. */
  TRANSIENT;

  /**
   * Maps a response status.
   *
   * @param status the HTTP status, 0 for a timeout or an I/O error
   * @return the outcome
   */
  public static WebPushOutcome ofStatus(int status) {
    if (status == 201 || status == 202) {
      return ACCEPTED;
    }
    if (status == 404 || status == 410) {
      return GONE;
    }
    if (status == 0 || status == 429 || status >= 500 && status <= 599) {
      return TRANSIENT;
    }
    return REJECTED;
  }
}
