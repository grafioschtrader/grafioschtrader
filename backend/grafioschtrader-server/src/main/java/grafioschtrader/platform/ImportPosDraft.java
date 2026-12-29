package grafioschtrader.platform;

import grafioschtrader.entities.ImportTransactionPos;

/**
 * An import position that is not stored yet, together with what can only be stored once the position has an ID: the
 * other side of a cash account transfer, or the reason why the document could not be evaluated.
 */
public final class ImportPosDraft {

  private final ImportTransactionPos position;
  private final Integer idTransactionImportTemplate;
  private final String lastMatchingProperty;
  private final String messageKey;
  private final Object[] messageArgs;
  private ImportPosDraft counterpart;

  private ImportPosDraft(ImportTransactionPos position, Integer idTransactionImportTemplate,
      String lastMatchingProperty, String messageKey, Object[] messageArgs) {
    this.position = position;
    this.idTransactionImportTemplate = idTransactionImportTemplate;
    this.lastMatchingProperty = lastMatchingProperty;
    this.messageKey = messageKey;
    this.messageArgs = messageArgs;
  }

  /**
   * Creates the draft of an evaluated position.
   *
   * @param position the position
   * @return the draft
   */
  public static ImportPosDraft of(ImportTransactionPos position) {
    return new ImportPosDraft(position, null, null, null, null);
  }

  /**
   * Creates the draft of a position that the user has to record.
   *
   * @param position                    position with the known values, without transaction type
   * @param idTransactionImportTemplate template that was applied
   * @param lastMatchingProperty        property of the template that decided, at most 12 characters
   * @param messageKey                  NLS key of the reason
   * @param messageArgs                 arguments of the reason
   * @return the draft
   */
  public static ImportPosDraft failed(ImportTransactionPos position, Integer idTransactionImportTemplate,
      String lastMatchingProperty, String messageKey, Object... messageArgs) {
    return new ImportPosDraft(position, idTransactionImportTemplate, lastMatchingProperty, messageKey, messageArgs);
  }

  /**
   * Links the two sides of a cash account transfer.
   *
   * @param side1 one side
   * @param side2 the other side
   */
  public static void connect(ImportPosDraft side1, ImportPosDraft side2) {
    side1.counterpart = side2;
    side2.counterpart = side1;
  }

  public ImportTransactionPos getPosition() {
    return position;
  }

  public ImportPosDraft getCounterpart() {
    return counterpart;
  }

  public boolean isFailed() {
    return messageKey != null;
  }

  public Integer getIdTransactionImportTemplate() {
    return idTransactionImportTemplate;
  }

  public String getLastMatchingProperty() {
    return lastMatchingProperty;
  }

  public String getMessageKey() {
    return messageKey;
  }

  public Object[] getMessageArgs() {
    return messageArgs;
  }
}
