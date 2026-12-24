package grafioschtrader.types;

/** What the research of the cause of an instrument defect has found. These values are saved in the database. */
public enum DefectResearchOutcome {

  /** At least one proved step of a security action stands in an open hint. */
  ACTIONS((byte) 1),

  /** At least one event that explains the defect is proved. */
  EVENTS((byte) 2),

  /** The instrument is still traded; another connector is needed. */
  STILL_TRADED((byte) 3),

  /** The sources do not settle the question. */
  UNCLEAR((byte) 4);

  private final byte value;

  DefectResearchOutcome(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static DefectResearchOutcome getByValue(byte value) {
    for (DefectResearchOutcome outcome : values()) {
      if (outcome.value == value) {
        return outcome;
      }
    }
    throw new IllegalArgumentException("Unknown DefectResearchOutcome: " + value);
  }
}
