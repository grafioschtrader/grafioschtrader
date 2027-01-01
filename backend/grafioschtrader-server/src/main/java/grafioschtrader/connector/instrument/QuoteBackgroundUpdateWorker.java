package grafioschtrader.connector.instrument;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

import grafioschtrader.GlobalConstants;
import grafioschtrader.entities.HistoryquoteUpdateLog;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.HistoryquoteUpdateLogJpaRepository;
import grafioschtrader.repository.HistoryquoteUpdateLogJpaRepository.ExchangeNewQuotes;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.StockexchangeJpaRepository;
import grafioschtrader.service.GlobalparametersService;

/**
 * Updates the historical prices of the securities separately for each stock exchange, as soon as
 * {@link GlobalConstants#WAIT_AFTER_SE_CLOSE_FOR_UPDATE_IN_MINUTES} have passed since its close.
 *
 * <p>
 * A background thread runs as long as the application does. It works only while {@code gt.update.price.by.exchange} is
 * greater than 0 and reads this parameter every minute, because the daily job also obeys a change at once: without
 * that, a change to 1 would leave the prices to nobody until the next restart.
 * </p>
 *
 * <p>
 * After an update the thread determines when the next exchange is due. Up to {@link #MAX_DELAY_IN_MINUTES} are added at
 * random. All instances wait for the same closing times; the spread avoids a predictable query pattern and lets a later
 * instance receive the prices from its GTNet peers.
 * </p>
 *
 * <p>
 * An unexpected error, for example an unreachable database, postpones the update and never ends the thread.
 * </p>
 */
@Component
public class QuoteBackgroundUpdateWorker
    implements DisposableBean, Runnable, ApplicationListener<ApplicationReadyEvent> {

  /** Upper limit of the random delay after an exchange has become due. */
  private static final int MAX_DELAY_IN_MINUTES = 20;

  /** Pause after an unexpected error. */
  private static final Duration RETRY_AFTER_ERROR = Duration.ofMinutes(15);

  /** Prices older than this are not looked at when the new ones of an update are counted. */
  private static final int NEW_QUOTE_DAYS_BACK = 30;

  @Autowired
  private StockexchangeJpaRepository stockexchangeJpaRepository;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private GlobalparametersService globalparametersService;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private HistoryquoteUpdateLogJpaRepository historyquoteUpdateLogJpaRepository;

  private final Logger log = LoggerFactory.getLogger(this.getClass());

  /** Opened when the application shuts down. Waiting on it ends the pause at once without interrupting an update. */
  private final CountDownLatch shutdown = new CountDownLatch(1);

  /** Time of the next update, null while the update per exchange is switched off. Only used by the thread itself. */
  private Instant nextUpdate;

  /**
   * Starts the background thread when the application is fully initialized.
   *
   * @param event the ApplicationReadyEvent indicating the application has finished starting up
   */
  @Override
  public void onApplicationEvent(ApplicationReadyEvent event) {
    Thread.ofPlatform().daemon().name("quote-background-update").start(this);
  }

  @Override
  public void run() {
    try {
      do {
        try {
          updateWhenDue(Instant.now());
        } catch (Exception e) {
          log.error("The price update per exchange failed, next attempt in {} minutes", RETRY_AFTER_ERROR.toMinutes(),
              e);
          nextUpdate = Instant.now().plus(RETRY_AFTER_ERROR);
        }
      } while (!shutdown.await(1, TimeUnit.MINUTES));
    } catch (InterruptedException ie) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * Runs the update when its time has come. Switched on, the first update runs immediately, for all exchanges whose
   * last close is not covered yet.
   */
  private void updateWhenDue(Instant now) {
    if (globalparametersService.getUpdatePriceByStockexchange() == 0) {
      if (nextUpdate != null) {
        log.info("Historical price update per exchange was switched off");
        nextUpdate = null;
      }
      return;
    }
    if (nextUpdate == null) {
      log.info("Historical price update per exchange was switched on");
      nextUpdate = now;
    }
    if (!now.isBefore(nextUpdate)) {
      List<Stockexchange> stockexchanges = stockexchangeJpaRepository.findByNoMarketValueFalse().stream()
          .filter(this::hasValidTimeZone).toList();
      updatePriceForStockexchange(stockexchanges.stream().filter(se -> se.isPriceUpdateDue(now)).toList(), now);
      // Based on the start of this update, so an exchange that became due while it was running is not skipped
      nextUpdate = determineNextUpdate(stockexchanges, now);
    }
  }

  /** One exchange with an unusable time zone must not stop the updates of all others. */
  private boolean hasValidTimeZone(Stockexchange stockexchange) {
    try {
      ZoneId.of(stockexchange.getTimeZone());
      return true;
    } catch (DateTimeException e) {
      log.warn("Exchange {} is left out of the price update: {}", stockexchange.getName(), e.getMessage());
      return false;
    }
  }

  /**
   * Processes price updates for securities associated with the specified stock exchanges. Retrieves all securities that
   * need historical quote updates for the given exchanges and logs information about the update process to both the
   * application log and the database.
   *
   * @param stockexchanges list of stock exchanges that are due for a price update
   * @param now            start of this update
   */
  private void updatePriceForStockexchange(List<Stockexchange> stockexchanges, Instant now) {
    if (stockexchanges.isEmpty()) {
      return;
    }

    // Create log entries for each exchange before starting update
    Map<Integer, HistoryquoteUpdateLog> logEntries = new HashMap<>();
    for (Stockexchange stockexchange : stockexchanges) {
      // securities count will be updated after the query
      HistoryquoteUpdateLog logEntry = new HistoryquoteUpdateLog(stockexchange.getIdStockexchange(),
          getMinutesSinceClose(stockexchange, now), 0);
      logEntries.put(stockexchange.getIdStockexchange(), historyquoteUpdateLogJpaRepository.save(logEntry));
    }

    try {
      List<Integer> idsStockexchange = stockexchanges.stream().map(Stockexchange::getIdStockexchange).toList();
      LocalDateTime started = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
      List<Security> securities = securityJpaRepository.catchAllUpSecurityHistoryquote(idsStockexchange);

      // Group securities by exchange to get per-exchange counts
      Map<Integer, Long> processedPerExchange = securities.stream()
          .collect(Collectors.groupingBy(s -> s.getStockexchange().getIdStockexchange(), Collectors.counting()));
      Map<Integer, Integer> newQuotesPerExchange = historyquoteUpdateLogJpaRepository
          .countSecuritiesWithNewQuotes(idsStockexchange, LocalDate.now().minusDays(NEW_QUOTE_DAYS_BACK), started)
          .stream().collect(Collectors.toMap(ExchangeNewQuotes::getIdStockexchange, ExchangeNewQuotes::getSecurities));

      // Update log entries with results
      for (Stockexchange stockexchange : stockexchanges) {
        Integer idStockexchange = stockexchange.getIdStockexchange();
        HistoryquoteUpdateLog logEntry = logEntries.get(idStockexchange);
        logEntry.setSecuritiesCount(processedPerExchange.getOrDefault(idStockexchange, 0L).intValue());
        logEntry.markSuccess(newQuotesPerExchange.getOrDefault(idStockexchange, 0));
        historyquoteUpdateLogJpaRepository.save(logEntry);

        log.info(
            "Exchange {}: time since close: {} min, securities processed: {}, with new prices: {}, index-update: {}",
            stockexchange.getName(), logEntry.getMinutesSinceClose(), logEntry.getSecuritiesCount(),
            logEntry.getSecuritiesUpdated(), getIndexOfStockexchange(stockexchange));
      }
    } catch (Exception e) {
      // Mark all log entries as failed
      for (HistoryquoteUpdateLog logEntry : logEntries.values()) {
        String errorMessage = e.getMessage();
        if (errorMessage != null && errorMessage.length() > 500) {
          errorMessage = errorMessage.substring(0, 500);
        }
        logEntry.markFailed(errorMessage);
        historyquoteUpdateLogJpaRepository.save(logEntry);
      }
      log.error("Failed to update historical prices for exchanges: {}",
          stockexchanges.stream().map(Stockexchange::getName).toList(), e);
    }
  }

  private int getMinutesSinceClose(Stockexchange stockexchange, Instant now) {
    Instant close = stockexchange.getLastSettledClose(now).atZone(ZoneId.of(stockexchange.getTimeZone())).toInstant();
    return (int) Duration.between(close, now).toMinutes();
  }

  /**
   * Retrieves the latest historical quote date for a stock exchange's index security. This information is used to track
   * when the exchange's index was last updated and can help determine if fresh market data is available.
   *
   * @param stockexchange the stock exchange to check for index update information
   * @return the date of the most recent historical quote for the exchange's index security, or null if no index
   *         security is configured or no quotes are available
   */
  private LocalDate getIndexOfStockexchange(Stockexchange stockexchange) {
    return stockexchange.getIdIndexUpdCalendar() == null ? null
        : historyquoteJpaRepository.getMaxDateByIdSecurity(stockexchange.getIdIndexUpdCalendar());
  }

  /**
   * Determines when the next exchange is due and adds the random delay. Without any exchange it is checked again after
   * an hour.
   */
  private Instant determineNextUpdate(List<Stockexchange> stockexchanges, Instant now) {
    Instant nextDue = stockexchanges.stream().map(se -> se.getNextPriceUpdateTime(now)).min(Instant::compareTo)
        .orElse(now.plus(Duration.ofHours(1)));
    Instant next = nextDue.plus(Duration.ofMinutes(ThreadLocalRandom.current().nextInt(MAX_DELAY_IN_MINUTES + 1)));
    log.info("Next historical price update per exchange at {}", next);
    return next;
  }

  /**
   * Lets the background thread end when the application shuts down.
   */
  @Override
  public void destroy() {
    shutdown.countDown();
  }

}
