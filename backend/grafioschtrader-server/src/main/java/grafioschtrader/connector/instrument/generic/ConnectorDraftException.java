package grafioschtrader.connector.instrument.generic;

/**
 * Refuses the draft of a generic connector or its check. The message is an NLS key, so that the user interface and an
 * assistant get the text in the language of the user.
 */
public class ConnectorDraftException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** Why the request is refused. */
  public enum Reason {
    /** A field breaks a rule. */
    INVALID,
    /** The instrument for the comparison does not exist or the tenant may not see it. */
    NOT_VISIBLE,
    /** Another check of the same user is still running. */
    BUSY
  }

  private final Reason reason;
  private final String path;
  private final String messageKey;
  private final transient Object[] messageArgs;

  public ConnectorDraftException(Reason reason, String path, String messageKey, Object... messageArgs) {
    super(reason + " " + path + " " + messageKey);
    this.reason = reason;
    this.path = path;
    this.messageKey = messageKey;
    this.messageArgs = messageArgs;
  }

  static ConnectorDraftException invalid(String path, String messageKey, Object... messageArgs) {
    return new ConnectorDraftException(Reason.INVALID, path, messageKey, messageArgs);
  }

  public Reason getReason() {
    return reason;
  }

  /** The complete path of the field, for example {@code endpoints[0].fieldMappings[1].targetField}. */
  public String getPath() {
    return path;
  }

  public String getMessageKey() {
    return messageKey;
  }

  public Object[] getMessageArgs() {
    return messageArgs;
  }
}
