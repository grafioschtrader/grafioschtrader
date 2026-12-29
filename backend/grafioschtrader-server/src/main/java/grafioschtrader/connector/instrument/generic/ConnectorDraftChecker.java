package grafioschtrader.connector.instrument.generic;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import grafioschtrader.GlobalConstants;
import grafioschtrader.connector.instrument.generic.ConnectorCheckCases.Case;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;

/**
 * Tries an unsaved connector definition with the same connector class that later loads the prices. All requests
 * together have one time limit. When it is over, the running request is interrupted and what was read until then stays
 * in the result.
 */
final class ConnectorDraftChecker {

  private static final Logger log = LoggerFactory.getLogger(ConnectorDraftChecker.class);

  /** Largest response of a check. 27 years of daily prices of a share take less than 2 MB as JSON. */
  static final long MAX_CHECK_BODY_BYTES = 5L * 1024 * 1024;
  private static final LocalDate OLDEST_TRADING_DAY = LocalDate.parse(GlobalConstants.OLDEST_TRADING_DAY);
  /** Calendar days that hold one and a half trading days, for five and for seven trading days a week. */
  private static final double DAYS_PER_SECURITY_ROW = 2.1;
  private static final double DAYS_PER_CURRENCY_ROW = 1.5;

  private final GenericConnectorHttp http;
  private final Clock clock;
  private final Duration timeLimit;

  ConnectorDraftChecker(GenericConnectorHttp http, Clock clock, Duration timeLimit) {
    this.http = http.withMaxBodyBytes(MAX_CHECK_BODY_BYTES);
    this.clock = clock;
    this.timeLimit = timeLimit;
  }

  /**
   * The requests of one endpoint so far. Only the thread of the check adds to it, and only while {@link Progress} is
   * open.
   *
   * @param endpoint the endpoint
   * @param pages    the first page and, when it was followed, the second one
   * @param oldest   the additional request for the start of a paged history, may hold one element
   */
  record EndpointRun(GenericConnectorEndpoint endpoint, List<EndpointProbe> pages, List<EndpointProbe> oldest) {
    EndpointRun(GenericConnectorEndpoint endpoint) {
      this(endpoint, new ArrayList<>(), new ArrayList<>());
    }
  }

  /** What the thread of the check has reached; the caller closes it when the time is over. */
  private static final class Progress {
    private final List<EndpointRun> runs = new ArrayList<>();
    private boolean closed;
    private boolean finished;

    synchronized void add(List<EndpointProbe> target, EndpointProbe probe) {
      if (!closed) {
        target.add(probe);
      }
    }

    synchronized EndpointRun start(GenericConnectorEndpoint endpoint) {
      EndpointRun run = new EndpointRun(endpoint);
      if (!closed) {
        runs.add(run);
      }
      return run;
    }

    synchronized void finish() {
      finished = !closed;
    }

    /** Returns whether the check was cut off. */
    synchronized boolean close() {
      closed = true;
      return !finished;
    }
  }

  /** Tells whether checking the definition would send a request at all. */
  static boolean sendsRequests(GenericConnectorDef def, ConnectorCheckCases cases) {
    return !def.isNeedsApiKey() && def.getEndpoints().stream().anyMatch(cases::covers);
  }

  /**
   * Checks a definition. A connector with an API key is not called, because its key may only reach the host an
   * administrator has seen.
   *
   * @param def   the definition of the draft
   * @param cases the instruments to try
   * @param ended called once when no request of this check is running any more, which can be after this method returned
   */
  ConnectorCheckResult check(GenericConnectorDef def, ConnectorCheckCases cases, Runnable ended) {
    LocalDate today = LocalDate.now(clock);
    if (!sendsRequests(def, cases)) {
      ended.run();
      return new ConnectorCheckEvaluator(def, cases, today).evaluate(List.of(), false);
    }
    Progress progress = new Progress();
    CountDownLatch done = new CountDownLatch(1);
    Thread thread = Thread.ofVirtual().name("connector-draft-check").start(() -> {
      try {
        run(def, cases, today, progress);
      } catch (RuntimeException | Error e) {
        log.error("Check of a connector draft failed", e);
      } finally {
        done.countDown();
        ended.run();
      }
    });
    try {
      done.await(timeLimit.toNanos(), TimeUnit.NANOSECONDS);
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
    boolean cutOff = progress.close();
    if (cutOff) {
      thread.interrupt();
    }
    return new ConnectorCheckEvaluator(def, cases, today).evaluate(progress.runs, cutOff);
  }

  private void run(GenericConnectorDef def, ConnectorCheckCases cases, LocalDate today, Progress progress) {
    GenericFeedConnector connector = new GenericFeedConnector(def, null, http);
    for (GenericConnectorEndpoint endpoint : def.getEndpoints()) {
      if (!cases.covers(endpoint)) {
        continue;
      }
      EndpointRun run = progress.start(endpoint);
      if ("FS_HISTORY".equals(endpoint.getFeedSupport())) {
        runHistory(connector, cases, today, progress, run);
      } else {
        LocalDate day = connector.needsDatePlaceholders(endpoint) ? today : null;
        probe(connector, cases, run, day, day, progress, run.pages());
      }
      if (Thread.currentThread().isInterrupted()) {
        return;
      }
    }
    progress.finish();
  }

  /**
   * Without {@code maxDataPoints} one request for the whole period. With it, the requests loading the prices would
   * send, but only as many as it takes to see that they work: a page that starts one and a half pages before today, the
   * page after it, and one from the oldest day for the start of the history.
   */
  private void runHistory(GenericFeedConnector connector, ConnectorCheckCases cases, LocalDate today, Progress progress,
      EndpointRun run) {
    Integer pageSize = run.endpoint().getMaxDataPoints();
    LocalDate from = cases.fromDate() == null ? OLDEST_TRADING_DAY : cases.fromDate();
    if (pageSize == null) {
      probe(connector, cases, run, from, today, progress, run.pages());
      return;
    }
    LocalDate firstPage = cases.fromDate() == null ? firstPageStart(run.endpoint(), pageSize, today) : from;
    EndpointProbe first = probe(connector, cases, run, firstPage, today, progress, run.pages());
    if (first.usable().isEmpty() || !ConnectorCheckEvaluator.isAscending(first)) {
      return;
    }
    if (first.lastUsableDate().isBefore(today)) {
      probe(connector, cases, run, first.lastUsableDate().plusDays(1), today, progress, run.pages());
    }
    if (cases.fromDate() == null && firstPage.isAfter(OLDEST_TRADING_DAY) && !Thread.currentThread().isInterrupted()) {
      probe(connector, cases, run, OLDEST_TRADING_DAY, today, progress, run.oldest());
    }
  }

  private static LocalDate firstPageStart(GenericConnectorEndpoint endpoint, int pageSize, LocalDate today) {
    double daysPerRow = "SECURITY".equals(endpoint.getInstrumentType()) ? DAYS_PER_SECURITY_ROW : DAYS_PER_CURRENCY_ROW;
    LocalDate start = today.minusDays((long) Math.ceil(daysPerRow * pageSize));
    return start.isBefore(OLDEST_TRADING_DAY) ? OLDEST_TRADING_DAY : start;
  }

  private static EndpointProbe probe(GenericFeedConnector connector, ConnectorCheckCases cases, EndpointRun run,
      LocalDate from, LocalDate to, Progress progress, List<EndpointProbe> target) {
    Case testCase = cases.of(run.endpoint());
    String ticker = connector.buildTicker(run.endpoint(), ConnectorCheckCases.extension(testCase, run.endpoint()),
        testCase.currencyPair());
    EndpointProbe probe = connector.probe(run.endpoint(), ticker, from, to, testCase.security(),
        testCase.currencyPair());
    if (!Thread.currentThread().isInterrupted()) {
      progress.add(target, probe);
    }
    return probe;
  }
}
