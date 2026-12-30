package grafioschtrader.platformimport;

/**
 * What can be wrong with an import template. An {@code ERROR} refuses saving. Only a blocking code also keeps a stored
 * template out of the import; the others leave a template that works for its documents in use.
 */
public enum TemplateFindingCode {

  END_MISSING(true, "gt.imptemplate.end.missing"), NO_FIELDS(true, "gt.imptemplate.no.fields"),
  CONFIG_LINE_INVALID(true, "gt.imptemplate.config.line"),
  TRANSACTION_TYPES_MISSING(true, "gt.imptemplate.missing.transactiontype"),
  UNKNOWN_TRANSACTION_TYPE(true, "gt.imptemplate.unknown.transactiontype"), REGEX_INVALID(true, "gt.imptemplate.regex"),
  DATE_FORMAT_INVALID(true, "gt.imptemplate.date"), TIME_FORMAT_INVALID(true, "gt.imptemplate.time"),
  ANCHOR_INVALID(true, "gt.imptemplate.anchor.config"),
  TRANSACTION_TYPE_FIELD_MISSING(true, "gt.imptemplate.field.required"),
  REQUIRED_FIELD_MISSING(false, "gt.imptemplate.field.required"), UNKNOWN_FIELD(false, "gt.imptemplate.field.unknown"),
  CAPTURING_GROUP(false, "gt.imptemplate.capturing.group"), UNKNOWN_CONFIG_KEY(false, "gt.imptemplate.config.key"),
  UNKNOWN_FLAG(false, "gt.imptemplate.flag"), CALC_ROUNDING_INVALID(false, "gt.imptemplate.calcrounding"),
  QUOTATION_DECIMALS_INVALID(false, "gt.imptemplate.quotationdecimals"),
  DELIMITER_MISSING(false, "gt.imptemplate.missing.delimiter"), CSV_ID_MISSING(false, "gt.imptemplate.missing.csv.id"),
  CSV_ID_NOT_UNIQUE(false, "gt.imptemplate.notunique.csv.id"),
  BOOKING_TEXT_INVALID(false, "gt.imptemplate.bookingtext"), PURPOSE_INVALID(false, "gt.imptemplate.purpose"),
  KEY_NOT_UNIQUE(false, "gt.imptemplate.notunique.key"), OWN_CSV_IMPORT(false, "gt.imptemplate.own.csv"),
  NO_SECURITY_FIELD(Severity.WARNING, "gt.imptemplate.no.security"),
  SINGLE_ANCHOR(Severity.WARNING, "gt.imptemplate.single.anchor"),
  NUMBER_FORMAT_BY_USER(Severity.WARNING, "gt.imptemplate.number.format"),
  PERSONAL_DATA_SUSPECTED(Severity.WARNING, "gt.imptemplate.personal.data");

  /** An error refuses saving, a warning is only shown. */
  public enum Severity {
    ERROR, WARNING
  }

  private final Severity severity;
  private final boolean blocking;
  private final String messageKey;

  TemplateFindingCode(boolean blocking, String messageKey) {
    this.severity = Severity.ERROR;
    this.blocking = blocking;
    this.messageKey = messageKey;
  }

  TemplateFindingCode(Severity severity, String messageKey) {
    this.severity = severity;
    this.blocking = false;
    this.messageKey = messageKey;
  }

  public Severity getSeverity() {
    return severity;
  }

  /** Whether a stored template with this finding is left out of the import. */
  public boolean isBlocking() {
    return blocking;
  }

  public String getMessageKey() {
    return messageKey;
  }
}
