package grafioschtrader.ppimport;

/**
 * Receives the progress of one import run. A background import reports it to the polling client; the synchronous
 * endpoints ignore it.
 */
public interface PpImportProgress {
  /** Progress sink of the synchronous endpoints. */
  PpImportProgress NONE = new PpImportProgress() {
    @Override
    public void total(int operations) {
    }

    @Override
    public void completed(int operations) {
    }
  };

  /**
   * Called once the plan is known and the writes begin.
   *
   * @param operations number of planned source bookings
   */
  void total(int operations);

  /**
   * Called after each saved source booking.
   *
   * @param operations number of source bookings saved so far
   */
  void completed(int operations);
}
