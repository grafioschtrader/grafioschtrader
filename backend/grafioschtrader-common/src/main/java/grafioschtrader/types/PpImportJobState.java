package grafioschtrader.types;

/** Life cycle of a background portfolio import. DONE and FAILED are terminal. */
public enum PpImportJobState {
  /** Accepted and waiting for a worker. */
  QUEUED,
  /** A worker checks or imports the file. */
  RUNNING,
  /** Finished with a report, which can still list errors and a rollback. */
  DONE,
  /** Ended without a report, for example after a lost write access. */
  FAILED
}
