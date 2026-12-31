package grafioschtrader.gtnet;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.exceptions.TaskInterruptException;
import grafiosch.gnet.dataset.GNetDatasetClient;
import grafiosch.gnet.dataset.GNetDatasetContract;
import grafiosch.gnet.dataset.GNetDatasetReader;
import grafiosch.gnet.dataset.GNetDatasetResult;
import grafiosch.gnet.dataset.GNetDatasetResult.Failure;
import grafiosch.gnet.dataset.GNetDatasetResult.Scope;
import grafiosch.gnet.dataset.GNetDatasetResult.Success;
import grafiosch.gnet.dataset.GNetDatasetSession;
import grafiosch.gnet.dataset.GNetDatasetSupplier;
import grafioschtrader.GlobalConstants;
import grafioschtrader.common.DateBusinessHelper;
import grafioschtrader.defect.DividendRanking;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Listing;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Payment;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Query;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Series;
import grafioschtrader.repository.DividendJpaRepository;
import grafioschtrader.repository.DividendMatcher;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.CreateType;
import grafioschtrader.validation.ValidCurrencyCodeValidator;

/**
 * Fills the dividends of securities without a working dividend connector with those of the GTNet peers. All peers are
 * asked, but the dividends of a security come from one of them only, since two sources would contradict each other. The
 * dividends this instance has obtained itself are never changed.
 *
 * <p>
 * Call it outside of a transaction, because every query waits for another server. Each security is stored in a
 * transaction of its own.
 * </p>
 */
@Service
public class SecurityDividendPeerService {

  private static final Logger log = LoggerFactory.getLogger(SecurityDividendPeerService.class);

  private static final Duration TIME_FOR_ALL = Duration.ofMinutes(10);
  /** Number of securities whose answers are kept until they are stored. */
  private static final int SLICE = 100;
  /** Smallest amounts the columns can hold after rounding. */
  private static final double MIN_AMOUNT = 0.5e-8;
  private static final double MIN_AMOUNT_ADJUSTED = 0.5e-10;
  private static final double MAX_AMOUNT = 1e12;
  /** Relative deviation of the adjusted amounts that is a rounding and no different split. */
  private static final double SAME_SPLITS = 0.001;
  /** Number of the latest common dividends whose amounts are compared. */
  private static final int COMPARED_AMOUNTS = 4;

  private static final GNetDatasetContract<List<Listing>, List<Series>> CONTRACT = new GNetDatasetContract<>(
      List.of(new GNetDatasetReader<>(SecurityDividendDatasetV1.DATASET, Query::new,
          answer -> Objects.requireNonNull(answer.series(), "series"))));

  private final GNetDatasetClient client;
  private final SecurityJpaRepository securities;
  private final DividendJpaRepository dividends;
  private final SecuritysplitJpaRepository securitysplits;
  private final GlobalparametersService globalparametersService;
  private final TransactionTemplate transaction;

  public SecurityDividendPeerService(GNetDatasetClient client, SecurityJpaRepository securities,
      DividendJpaRepository dividends, SecuritysplitJpaRepository securitysplits,
      GlobalparametersService globalparametersService, PlatformTransactionManager transactionManager) {
    this.client = client;
    this.securities = securities;
    this.dividends = dividends;
    this.securitysplits = securitysplits;
    this.globalparametersService = globalparametersService;
    this.transaction = new TransactionTemplate(transactionManager);
  }

  /**
   * The outcome of a run.
   *
   * @param asked    number of securities the peers were asked for
   * @param stored   number of securities that got the dividends of a peer
   * @param rejected number of securities with an answer of which none could be used
   * @param complete false when the time was used up before all securities were asked for
   */
  public record LoadResult(int asked, int stored, int rejected, boolean complete) {
  }

  /** A usable series and where it comes from. */
  private record Offer(String domain, List<Payment> payments) {

    LocalDate firstExDate() {
      return payments.getFirst().exDate();
    }

    LocalDate lastExDate() {
      return payments.getLast().exDate();
    }
  }

  /**
   * Loads the dividends of all securities without a working dividend connector whose dividends are due.
   *
   * @return the outcome
   */
  public LoadResult loadDue() {
    return load(dividends.getIdSecurityForPeerUpdate(GlobalConstants.DIVIDEND_FREQUENCY_PLUS_DAY,
        globalparametersService.getMaxDividendRetry(), LocalDate.now(ZoneOffset.UTC)));
  }

  /**
   * Loads the dividends of some securities. A security that may not be named to a peer, or whose dividend connector
   * works, is left out.
   *
   * @param idSecuritycurrencies the securities
   * @return the outcome
   * @throws TaskInterruptException when the thread is interrupted; what has been stored stays
   */
  public LoadResult load(Collection<Integer> idSecuritycurrencies) {
    // At random, so a run that ends early does not always leave out the same securities
    List<Integer> ids = new ArrayList<>(idSecuritycurrencies);
    Collections.shuffle(ids);
    GNetDatasetSession session = new GNetDatasetSession(TIME_FOR_ALL);
    short maxRetry = globalparametersService.getMaxDividendRetry();
    int asked = 0;
    int stored = 0;
    int rejected = 0;
    for (int start = 0; start < ids.size() && !session.isExpired(); start += SLICE) {
      // Visibility, ISIN and connector are read here, right before sending
      Map<Listing, Integer> slice = new LinkedHashMap<>();
      securities.findAllById(ids.subList(start, Math.min(ids.size(), start + SLICE))).stream()
          .filter(security -> mayUsePeers(security, maxRetry))
          .forEach(security -> slice.put(toListing(security), security.getIdSecuritycurrency()));
      Map<Listing, List<Offer>> offers = slice.isEmpty() ? Map.of() : askPeers(session, List.copyOf(slice.keySet()));
      asked += slice.size();
      for (Map.Entry<Listing, List<Offer>> offer : offers.entrySet()) {
        if (store(slice.get(offer.getKey()), offer.getKey(), offer.getValue(), maxRetry)) {
          stored++;
        } else {
          rejected++;
        }
      }
    }
    LoadResult result = new LoadResult(asked, stored, rejected, !session.isExpired());
    log.info("Dividends of GTNet peers: {}", result);
    return result;
  }

  /**
   * Adjusts the dividends of a peer to the present splits of the security. The amounts as paid stay.
   *
   * @param idSecuritycurrency the security
   */
  public void adjustToSplits(Integer idSecuritycurrency) {
    if (!dividends.existsByIdSecuritycurrencyAndCreateType(idSecuritycurrency, CreateType.PEER_CREATED.getValue())) {
      return;
    }
    transaction.executeWithoutResult(_ -> securities.findByIdForSecurityAction(idSecuritycurrency).ifPresent(_ -> {
      List<Securitysplit> splits = securitysplits.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecuritycurrency);
      List<Dividend> ofPeer = dividends.findByIdSecuritycurrencyAndCreateTypeOrderByExDateAsc(idSecuritycurrency,
          CreateType.PEER_CREATED.getValue());
      ofPeer.forEach(
          dividend -> dividend.setAmountAdjusted(adjusted(dividend.getAmount(), dividend.getExDate(), splits)));
      dividends.saveAll(ofPeer);
    }));
  }

  private static boolean mayUsePeers(Security security, short maxRetry) {
    return SecurityActionHintService.isEligible(security) && security.canHaveDividendConnector()
        && !security.hasWorkingDividendConnector(maxRetry);
  }

  private static Listing toListing(Security security) {
    return new Listing(security.getIsin(), security.getCurrency());
  }

  private static double adjusted(double amount, LocalDate exDate, List<Securitysplit> splits) {
    return amount / Securitysplit.calcSplitFatorForFromDate(splits, exDate);
  }

  // ---- asking

  /** The usable series of all peers by security, in the order the peers were asked. */
  private Map<Listing, List<Offer>> askPeers(GNetDatasetSession session, List<Listing> listings) {
    Map<Listing, List<Offer>> offers = new HashMap<>();
    for (GNetDatasetSupplier<List<Listing>, List<Series>> supplier : client.suppliers(session, CONTRACT)) {
      int batchSize = client.batchSize(supplier);
      boolean goOn = true;
      for (int start = 0; goOn && start < listings.size(); start += batchSize) {
        goOn = ask(session, supplier, listings.subList(start, Math.min(listings.size(), start + batchSize)), offers);
      }
    }
    return offers;
  }

  /**
   * Asks one peer for some securities, for fewer at a time when its answer becomes too large.
   *
   * @return false when the peer need not be asked any further in this run
   */
  private boolean ask(GNetDatasetSession session, GNetDatasetSupplier<List<Listing>, List<Series>> supplier,
      List<Listing> batch, Map<Listing, List<Offer>> offers) {
    if (Thread.currentThread().isInterrupted()) {
      throw new TaskInterruptException(new InterruptedException());
    }
    GNetDatasetResult<List<Series>> result = client.ask(session, supplier, batch);
    return switch (result) {
    case Success<List<Series>>(List<Series> series) -> {
      addOffers(supplier.peer().getDomainRemoteName(), series, batch, offers);
      yield true;
    }
    case Failure<List<Series>>(Scope scope, String _) when scope == Scope.SIZE && batch.size() > 1 -> {
      int middle = batch.size() / 2;
      yield ask(session, supplier, batch.subList(0, middle), offers)
          && ask(session, supplier, batch.subList(middle, batch.size()), offers);
    }
    case Failure<List<Series>>(Scope scope, String _) -> !session.isExpired()
        && (scope == Scope.QUERY || scope == Scope.SIZE);
    };
  }

  // ---- checks of a received series

  /** Keeps the usable series of requested securities; one stated several times contradicts itself and is left out. */
  private static void addOffers(String domain, List<Series> received, List<Listing> batch,
      Map<Listing, List<Offer>> offers) {
    Set<Listing> requested = Set.copyOf(batch);
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    received.stream().filter(Objects::nonNull)
        .collect(Collectors.groupingBy(series -> new Listing(series.isin(), series.currency())))
        .forEach((listing, stated) -> {
          if (!requested.contains(listing)) {
            return;
          }
          List<Payment> payments = stated.getFirst().payments();
          if (stated.size() > 1 || !isUsable(payments, today)) {
            log.warn("The dividends of {} from {} cannot be used", listing.isin(), domain);
            return;
          }
          offers.computeIfAbsent(listing, _ -> new ArrayList<>())
              .add(new Offer(domain,
                  payments.stream()
                      .collect(Collectors.toMap(p -> List.of(p.exDate(), p.amount(), p.currency()), p -> p,
                          (first, _) -> first, LinkedHashMap::new))
                      .values().stream().sorted(Comparator.comparing(Payment::exDate)).toList()));
        });
  }

  private static boolean isUsable(List<Payment> payments, LocalDate today) {
    return payments != null && !payments.isEmpty() && payments.size() <= SecurityDividendDatasetProvider.MAX_PAYMENTS
        && payments.stream().allMatch(payment -> isUsable(payment, today));
  }

  private static boolean isUsable(Payment payment, LocalDate today) {
    LocalDate oldest = DateBusinessHelper.getOldestTradingDayAsLocalDate();
    return payment != null && payment.exDate() != null && !payment.exDate().isBefore(oldest)
        && !payment.exDate().isAfter(today) && (payment.payDate() == null || !payment.payDate().isBefore(oldest))
        && isUsable(payment.amount(), MIN_AMOUNT) && isUsable(payment.amountAdjusted(), MIN_AMOUNT_ADJUSTED)
        && payment.currency() != null && payment.currency().equals(payment.currency().trim().toUpperCase(Locale.ROOT))
        && new ValidCurrencyCodeValidator().isValid(payment.currency(), null);
  }

  /** False for a number that is none as well, since every comparison with it is false. */
  private static boolean isUsable(Double amount, double minimum) {
    return amount != null && amount >= minimum && amount < MAX_AMOUNT;
  }

  /**
   * The most suitable series first: one that is up to date before one that ended earlier, then the one that reaches
   * back furthest, then the one of the peer with the higher priority.
   */
  private static List<Offer> bestFirst(List<Offer> offers) {
    LocalDate upToDate = offers.stream().map(Offer::lastExDate).max(Comparator.naturalOrder()).orElseThrow()
        .minusDays(DividendRanking.SAME_EVENT_DAYS);
    return offers.stream().sorted(
        Comparator.comparing((Offer offer) -> offer.lastExDate().isBefore(upToDate)).thenComparing(Offer::firstExDate))
        .toList();
  }

  // ---- storing

  /**
   * Stores the first suitable series of one security. A failure concerns this security only.
   *
   * @return true when a series was used
   */
  private boolean store(Integer idSecuritycurrency, Listing asked, List<Offer> offers, short maxRetry) {
    try {
      return Boolean.TRUE.equals(transaction.execute(_ -> {
        // The lock comes first, so everything read after it is the state no other change can alter any more
        Security security = securities.findByIdForSecurityAction(idSecuritycurrency).orElse(null);
        if (security == null || !toListing(security).equals(asked) || !mayUsePeers(security, maxRetry)) {
          return false;
        }
        List<Securitysplit> splits = securitysplits.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecuritycurrency);
        List<Dividend> stored = dividends.findByIdSecuritycurrencyOrderByExDateAsc(idSecuritycurrency);
        for (Offer offer : bestFirst(offers)) {
          Optional<List<Dividend>> suitable = toDividends(idSecuritycurrency, offer, splits, stored);
          if (suitable.isPresent()) {
            replaceDividendsOfPeer(suitable.get(), stored);
            return true;
          }
        }
        return false;
      }));
    } catch (RuntimeException e) {
      log.error("The dividends of a peer could not be stored for security {}", idSecuritycurrency, e);
      return false;
    }
  }

  /**
   * Converts a series unless it contradicts what this instance knows about the security.
   *
   * @return the dividends adjusted to the splits of this instance, empty when the series must not be used
   */
  private static Optional<List<Dividend>> toDividends(Integer idSecuritycurrency, Offer offer,
      List<Securitysplit> splits, List<Dividend> stored) {
    List<Dividend> converted = new ArrayList<>();
    LocalDateTime now = LocalDateTime.now();
    for (Payment payment : offer.payments()) {
      double adjusted = adjusted(payment.amount(), payment.exDate(), splits);
      if (Math.abs(adjusted - payment.amountAdjusted()) > SAME_SPLITS * payment.amountAdjusted()) {
        log.info("The dividends of security {} from {} are not used, the splits before {} differ", idSecuritycurrency,
            offer.domain(), payment.exDate());
        return Optional.empty();
      }
      Dividend dividend = new Dividend(idSecuritycurrency, payment.exDate(), payment.payDate(), payment.amount(),
          adjusted, payment.currency(), CreateType.PEER_CREATED);
      dividend.setCreateModifyTime(now);
      converted.add(dividend);
    }
    if (!agreesWithOwn(converted, stored)) {
      log.info("The dividends of security {} from {} are not used, the amounts differ from the stored ones",
          idSecuritycurrency, offer.domain());
      return Optional.empty();
    }
    return Optional.of(converted);
  }

  /**
   * Compares the latest amounts with those of the own dividends on about the same days. The own ones may have been
   * calculated with older splits when their connector failed before a split.
   */
  private static boolean agreesWithOwn(List<Dividend> converted, List<Dividend> stored) {
    List<Dividend> own = stored.stream()
        .filter(dividend -> dividend.getCreateType() != CreateType.PEER_CREATED && dividend.getAmountAdjusted() > 0)
        .toList();
    List<Double> deviations = converted.reversed().stream()
        .flatMap(dividend -> deviationFromNearest(dividend, own).stream()).limit(COMPARED_AMOUNTS).sorted().toList();
    return deviations.isEmpty() || deviations.get(deviations.size() / 2) <= DividendRanking.SAME_AMOUNT_PERCENT;
  }

  /** Deviation in percent from the nearest own dividend in the same currency, empty when none is near enough. */
  private static Optional<Double> deviationFromNearest(Dividend dividend, List<Dividend> own) {
    return own.stream()
        .filter(other -> DividendMatcher.daysBetween(dividend, other) <= DividendRanking.SAME_EVENT_DAYS
            && Objects.equals(dividend.getCurrency(), other.getCurrency()))
        .min(Comparator.comparingLong((Dividend other) -> DividendMatcher.daysBetween(dividend, other))
            .thenComparingDouble(other -> Math.abs(dividend.getAmountAdjusted() - other.getAmountAdjusted())))
        .map(other -> Math.abs(dividend.getAmountAdjusted() / other.getAmountAdjusted() - 1) * 100);
  }

  /** Earlier dividends of a peer outside the period of the series stay, an earlier series may have been longer. */
  private void replaceDividendsOfPeer(List<Dividend> series, List<Dividend> stored) {
    LocalDate first = series.getFirst().getExDate();
    LocalDate last = series.getLast().getExDate();
    Map<Boolean, List<Dividend>> byReplaced = stored.stream()
        .collect(Collectors.partitioningBy(dividend -> dividend.getCreateType() == CreateType.PEER_CREATED
            && !dividend.getExDate().isBefore(first) && !dividend.getExDate().isAfter(last)));
    dividends.deleteAll(byReplaced.get(true));
    dividends.saveAll(DividendMatcher.withoutCounterpart(series, byReplaced.get(false)));
  }
}
