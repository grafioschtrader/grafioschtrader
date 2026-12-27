package grafioschtrader.defect;

/** What speaks against the end of a security, so that it is offered but not recommended. */
public enum EndProblem {

  /** Prices or transactions are later than the end other instances state, here, there or at a connector. */
  END_LATER_PRICES,

  /** Other instances state different ends. */
  END_DIFFERENT_DATES,

  /** An open hint says that the security may have got a successor. */
  END_OPEN_HINT;
}
