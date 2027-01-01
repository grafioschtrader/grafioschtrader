package grafioschtrader.priceupdate.historyquote;

import java.text.ParseException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import grafiosch.entities.Globalparameters;
import grafiosch.entities.User;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.connector.ConnectorHelper;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.IFeedConnector.DownloadLink;
import grafioschtrader.connector.instrument.generic.GenericFeedConnector;
import grafioschtrader.dto.IHistoryquoteQualityFlat;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.reportviews.historyquotequality.HistoryquoteQualityGrouped;
import grafioschtrader.reportviews.historyquotequality.HistoryquoteQualityHead;
import grafioschtrader.repository.GenericConnectorEndpointJpaRepository;
import grafioschtrader.repository.ISecuritycurrencyService;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import jakarta.persistence.EntityManager;

/**
 * Update or load historical prices thru the connector for securities or currency pair.
 *
 * <p>
 * <strong>Transactions:</strong> this class is instantiated with {@code new} from the {@code @PostConstruct} of the
 * owning repository implementation, so it is not a Spring bean and {@code @Transactional} on its methods would have no
 * effect. The transaction boundary is owned by the calling repository fragment method, and it must stay narrow: the
 * methods below contact external data providers over HTTP before saving, so a transaction spanning many instruments
 * would hold their {@code securitycurrency} row locks for the whole run.
 * </p>
 *
 * @param <S>
 */
public class HistoryquoteThruConnector<S extends Securitycurrency<S>> extends BaseHistoryquoteThru<S> {

  private final Logger log = LoggerFactory.getLogger(this.getClass());

  private final EntityManager entityManager;

  private final List<IFeedConnector> feedConnectorbeans;
  private final IHistoryquoteEntityAccess<S> historyquoteEntityAccess;
  private final Class<S> entityType;
  private final GenericConnectorEndpointJpaRepository genericConnectorEndpointJpaRepository;

  public HistoryquoteThruConnector(EntityManager entityManager, GlobalparametersService globalparametersService,
      List<IFeedConnector> feedConnectorbeans, IHistoryquoteEntityAccess<S> historyquoteEntityAccess,
      Class<S> entityType, GenericConnectorEndpointJpaRepository genericConnectorEndpointJpaRepository) {
    super(globalparametersService, historyquoteEntityAccess);
    this.entityManager = entityManager;
    this.feedConnectorbeans = feedConnectorbeans;
    this.historyquoteEntityAccess = historyquoteEntityAccess;
    this.entityType = entityType;
    this.genericConnectorEndpointJpaRepository = genericConnectorEndpointJpaRepository;
  }

  @Override
  public S createHistoryQuotesAndSave(final ISecuritycurrencyService<S> securitycurrencyService, S securitycurrency,
      final LocalDate fromDate, final LocalDate toDate) {
    final short retryBeforeLoad = securitycurrency.getRetryHistoryLoad();
    short retryHistoryLoad = retryBeforeLoad;
    boolean failed = false;

    try {
      final IFeedConnector feedConnector = getConnectorHistoricalForSecuritycurrency(securitycurrency);
      boolean needGapFiller = securitycurrency instanceof Security security
          && security.getStockexchange().getIdIndexUpdCalendar() != null
              ? feedConnector.needHistoricalGapFiller(security)
              : false;
      if (feedConnector != null) {
        HistoryquoteDataChange hdc = createWithHistoryQuoteWithConnector(securitycurrencyService, securitycurrency,
            feedConnector, fromDate, toDate, needGapFiller);

        if (hdc.removeFromDate != null) {
          historyquoteEntityAccess.getHistoryquoteJpaRepository().deleteByIdSecuritycurrencyAndDateGreaterThanEqual(
              securitycurrency.getIdSecuritycurrency(), hdc.historyquotes.getFirst().getDate());
          securitycurrency = securitycurrencyService.getJpaRepository()
              .findByIdSecuritycurrency(securitycurrency.getIdSecuritycurrency());
        }
        retryHistoryLoad = 0;
        markGenericEndpointUsed(feedConnector, securitycurrency);
        addHistoryquotesToSecurity(securitycurrency, hdc.historyquotes, hdc.correctedFromDate, hdc.toDateCalc);

        if (needGapFiller) {
          securitycurrency = securitycurrencyService.getJpaRepository().save(securitycurrency);
          addHistoryquotesToSecurity(securitycurrency, securitycurrencyService.fillGap(securitycurrency), fromDate,
              toDate);
        }
      }
    } catch (final ParseException pe) {
      log.error(pe.getMessage() + "Offset: " + pe.getErrorOffset(), pe);
      failed = true;
    } catch (final Exception ex) {
      rethrowConflictOfSurroundingTransaction(ex);
      failed = true;
      log.error(ex.getMessage() + " " + securitycurrency, ex);
    }
    if (failed) {
      registerFailedLoad(securitycurrency, retryHistoryLoad);
    } else if (retryHistoryLoad == 0) {
      HistoryRetryPauses.registerSuccess(securitycurrency);
    }
    if (fromDate == null && toDate == null) {
      securitycurrency.setFullLoadTimestamp(LocalDateTime.now());
    }
    try {
      return securitycurrencyService.getJpaRepository().save(securitycurrency);
    } catch (final RuntimeException ex) {
      rethrowConflictOfSurroundingTransaction(ex);
      log.error("Could not save the history quotes of " + securitycurrency, ex);
      return saveFailedHistoryLoad(securitycurrencyService, securitycurrency.getIdSecuritycurrency(), retryBeforeLoad);
    }
  }

  /**
   * Passes a conflict with another transaction on to the caller that has opened the transaction. Nothing more can be
   * written in it, not even the failed attempt, and only the caller can repeat the load in a new one, see
   * {@link SecurityHistoryRebuilder}.
   */
  private static void rethrowConflictOfSurroundingTransaction(final Exception ex) {
    if (ex instanceof RuntimeException conflict && TransactionSynchronizationManager.isActualTransactionActive()
        && SecurityHistoryRebuilder.isConcurrentChange(conflict)) {
      throw conflict;
    }
  }

  private void registerFailedLoad(S securitycurrency, short retryBeforeLoad) {
    globalparametersService.getHistoryRetryPauses().registerFailure(securitycurrency, retryBeforeLoad,
        globalparametersService.getMaxHistoryRetry(), LocalDate.now());
  }

  /**
   * Counts a load whose quotes could not be stored, for example because of a date delivered twice. The quotes are left
   * out by working on a freshly read entity. Without this the exception would end a parallel load of many instruments,
   * and the instrument would stay without quotes while it did not count as failed.
   */
  private S saveFailedHistoryLoad(final ISecuritycurrencyService<S> securitycurrencyService, Integer idSecuritycurrency,
      short retryBeforeLoad) {
    S securitycurrency = securitycurrencyService.getJpaRepository().findByIdSecuritycurrency(idSecuritycurrency);
    registerFailedLoad(securitycurrency, retryBeforeLoad);
    return securitycurrencyService.getJpaRepository().save(securitycurrency);
  }

  /**
   * Saves pre-fetched historical quotes (e.g., from GTNet) for a security/currency. This method performs the same
   * entity updates as createHistoryQuotesAndSave but uses provided historyquotes instead of fetching from a connector.
   *
   * @param securitycurrencyService the service for saving
   * @param securitycurrency        the security or currency pair
   * @param historyquotes           the pre-fetched historical quotes to save
   * @param fromDate                the start date of the data range (null for full load)
   * @param toDate                  the end date of the data range (null for full load)
   * @return the saved security/currency with updated historyquotes
   */
  public S savePrefetchedHistoryQuotes(final ISecuritycurrencyService<S> securitycurrencyService, S securitycurrency,
      final List<Historyquote> historyquotes, final LocalDate fromDate, final LocalDate toDate) {
    return savePrefetchedHistoryQuotesInternal(securitycurrencyService, securitycurrency, historyquotes, fromDate,
        toDate, _ -> (short) 0);
  }

  /**
   * Variant of {@link #savePrefetchedHistoryQuotes} for the GTNet-only fallback path. The retry counter is capped down
   * to {@code connectorRetryCap} (i.e. gt.history.retry) instead of being reset to zero — this preserves the "connector
   * is broken" signal for monitoring while granting GTNet a fresh fallback budget.
   *
   * @param connectorRetryCap the connector retry cap; counter is set to {@code min(currentValue, connectorRetryCap)}
   */
  public S savePrefetchedHistoryQuotesAsFallback(final ISecuritycurrencyService<S> securitycurrencyService,
      S securitycurrency, final List<Historyquote> historyquotes, final LocalDate fromDate, final LocalDate toDate,
      short connectorRetryCap) {
    return savePrefetchedHistoryQuotesInternal(securitycurrencyService, securitycurrency, historyquotes, fromDate,
        toDate, current -> (short) Math.min((int) current, (int) connectorRetryCap));
  }

  private S savePrefetchedHistoryQuotesInternal(final ISecuritycurrencyService<S> securitycurrencyService,
      S securitycurrency, final List<Historyquote> historyquotes, final LocalDate fromDate, final LocalDate toDate,
      java.util.function.Function<Short, Short> retryRule) {

    if (historyquotes == null || historyquotes.isEmpty()) {
      return securitycurrency;
    }

    // Re-fetch entity to attach it to the current Hibernate session.
    // The passed entity may have been loaded in a different (now closed) session,
    // causing LazyInitializationException when accessing historyquoteList.
    final Integer idSecuritycurrency = securitycurrency.getIdSecuritycurrency();
    securitycurrency = securitycurrencyService.getJpaRepository().findByIdSecuritycurrency(idSecuritycurrency);

    // Set idSecuritycurrency on each historyquote and normalize 0-valued OHLCV from remote peers to NULL
    historyquotes.forEach(hq -> {
      hq.setIdSecuritycurrency(idSecuritycurrency);
      hq.resetNonPositiveOhlcvToNull();
    });

    // Apply caller-supplied retry rule (reset to 0 for connector success, cap-down for GTNet fallback success)
    securitycurrency.setRetryHistoryLoad(retryRule.apply(securitycurrency.getRetryHistoryLoad()));

    // Add historyquotes to entity
    addHistoryquotesToSecurity(securitycurrency, historyquotes, fromDate, toDate);

    // Update full load timestamp if this was a full load
    if (fromDate == null && toDate == null) {
      securitycurrency.setFullLoadTimestamp(LocalDateTime.now());
    }

    return securitycurrencyService.getJpaRepository().save(securitycurrency);
  }

  @Override
  public String getSecuritycurrencyHistoricalDownloadLinkAsUrlStr(S securitycurrency) {
    final IFeedConnector feedConnector = getConnectorHistoricalForSecuritycurrency(securitycurrency);
    if (feedConnector != null) {
      return feedConnector.isDownloadLinkCreatedLazy().contains(DownloadLink.DL_LAZY_HISTORY) ? LINK_DOWNLOAD_LAZY
          : createDownloadLink(securitycurrency, feedConnector);
    }
    return null;
  }

  @Override
  public String createDownloadLink(S securitycurrency, IFeedConnector feedConnector) {
    if (ConnectorHelper.canAccessConnectorApiKey(feedConnector) && (feedConnector != null
        && !feedConnector.isDownloadLinkCreatedLazy().contains(DownloadLink.DL_HISTORY_FORCE_BACKEND))) {
      if (securitycurrency instanceof Security security) {
        return (feedConnector == null) ? null : feedConnector.getSecurityHistoricalDownloadLink(security);
      } else {
        return (feedConnector == null) ? null
            : feedConnector.getCurrencypairHistoricalDownloadLink((Currencypair) securitycurrency);
      }
    } else {
      return getDownlinkWithApiKey(securitycurrency, false);
    }
  }

  /**
   * Marks the generic connector endpoint as successfully used if the feed connector is a GenericFeedConnector. Also
   * transfers ownership to system (createdBy=0) if all endpoints of the connector have been used.
   */
  private void markGenericEndpointUsed(IFeedConnector feedConnector, S securitycurrency) {
    if (genericConnectorEndpointJpaRepository != null && feedConnector instanceof GenericFeedConnector gfc) {
      String instrumentType = securitycurrency instanceof Security ? "SECURITY" : "CURRENCY";
      Integer idConnector = gfc.getConnectorDef().getIdGenericConnector();
      int updated = genericConnectorEndpointJpaRepository.markEndpointUsedSuccessfully(idConnector,
          IFeedConnector.FeedSupport.FS_HISTORY.name(), instrumentType);
      if (updated > 0) {
        genericConnectorEndpointJpaRepository.transferOwnershipIfAllEndpointsUsed(idConnector);
      }
    }
  }

  private IFeedConnector getConnectorHistoricalForSecuritycurrency(final Securitycurrency<?> securitycurrency) {
    return ConnectorHelper.getConnectorByConnectorId(feedConnectorbeans, securitycurrency.getIdConnectorHistory(),
        IFeedConnector.FeedSupport.FS_HISTORY);
  }

  @Override
  public List<S> catchAllUpSecuritycurrencyHistoryquote(List<Integer> idsStockexchange) {
    final List<S> catchUp = retryAfterPause(idsStockexchange);
    catchUp.addAll(super.catchAllUpSecuritycurrencyHistoryquote(idsStockexchange));
    return catchUp;
  }

  /**
   * Requests the instruments again whose pause after exhausted retries is over. With GTNet this must run before its
   * fallback: prices a peer has just delivered would leave nothing to request, and the connector would never be found
   * to work again.
   *
   * @param idsStockexchange list of stock exchange IDs to filter by (null or empty = all instruments)
   * @return the instruments whose connector answered
   */
  List<S> retryAfterPause(List<Integer> idsStockexchange) {
    final List<InstrumentWithLastDate<S>> due = findDueAfterPause(idsStockexchange);
    if (due.isEmpty()) {
      return new ArrayList<>();
    }
    log.info("{} instruments of {} are due for a further attempt after a pause", due.size(),
        entityType.getSimpleName());
    final List<S> catchUp = catchUpEmptyHistoryquote(
        due.stream().filter(paused -> paused.date() == null).map(InstrumentWithLastDate::securityCurrency).toList());
    catchUp.addAll(fillHistoryquoteForSecuritiesCurrencies(
        due.stream().filter(paused -> paused.date() != null).collect(Collectors.toList()), LocalDate.now(),
        idsStockexchange != null && !idsStockexchange.isEmpty()));
    return catchUp;
  }

  /**
   * Finds the instruments that have reached {@code gt.history.retry} and whose pause is over. One that reached the
   * limit without a pause being recorded, for example before this setting existed, is due at once. Expired securities
   * are left out.
   *
   * <p>
   * The rows are read with {@code getResultList()} and not as a stream: the daily job calls this without a transaction,
   * and the shared entity manager is then closed before a result stream is consumed.
   * </p>
   */
  List<InstrumentWithLastDate<S>> findDueAfterPause(List<Integer> idsStockexchange) {
    final HistoryRetryPauses pauses = globalparametersService.getHistoryRetryPauses();
    if (pauses.days().isEmpty()) {
      return List.of();
    }
    final LocalDate today = LocalDate.now();
    return entityManager
        .createQuery(
            "SELECT s, MAX(h.date) FROM " + entityType.getSimpleName() + " s LEFT JOIN s.historyquoteList h "
                + "WHERE s.idConnectorHistory IS NOT NULL AND s.retryHistoryLoad >= ?1 AND (s.historyNextAttempt <= ?2 "
                + "OR (s.historyNextAttempt IS NULL AND s.historyPauseStep < ?3)) GROUP BY s.idSecuritycurrency",
            Object[].class)
        .setParameter(1, globalparametersService.getMaxHistoryRetry()).setParameter(2, today)
        .setParameter(3, (short) pauses.days().size()).getResultList().stream()
        .map(row -> new InstrumentWithLastDate<>(entityType.cast(row[0]), (LocalDate) row[1]))
        .filter(paused -> isActiveOnExchange(paused.securityCurrency(), today, idsStockexchange)).toList();
  }

  /** Currency pairs neither expire nor belong to an exchange and are always accepted. */
  private boolean isActiveOnExchange(S securitycurrency, LocalDate today, List<Integer> idsStockexchange) {
    if (securitycurrency instanceof Security security) {
      return !security.getActiveToDate().isBefore(today) && isOnExchange(securitycurrency, idsStockexchange);
    }
    return true;
  }

  /**
   * Limits an update after the close of some exchanges to their instruments. There are many such updates a day, and an
   * instrument that failed in each of them would use up its attempts within hours instead of days.
   *
   * @param idsStockexchange list of stock exchange IDs to filter by (null or empty = all instruments)
   * @return true for an instrument of these exchanges, and always for a currency pair
   */
  static boolean isOnExchange(Securitycurrency<?> securitycurrency, List<Integer> idsStockexchange) {
    return idsStockexchange == null || idsStockexchange.isEmpty() || !(securitycurrency instanceof Security security)
        || idsStockexchange.contains(security.getStockexchange().getIdStockexchange());
  }

  /** An instrument to load, with the date of its last price or null when it has none. */
  record InstrumentWithLastDate<S extends Securitycurrency<S>>(S securityCurrency, LocalDate date)
      implements SecurityCurrencyMaxHistoryquoteData<S> {
    @Override
    public S getSecurityCurrency() {
      return securityCurrency;
    }

    @Override
    public LocalDate getDate() {
      return date;
    }
  }

  /**
   * Loads and stores the prices of all instruments that have a connector and attempts left but no price yet.
   *
   * @param idsStockexchange list of stock exchange IDs to filter by (null or empty = all instruments)
   * @return the instruments whose connector answered
   */
  @Override
  protected List<S> fillEmptyHistoryquote(List<Integer> idsStockexchange) {
    return catchUpEmptyHistoryquote(findEmptyHistoryquote(idsStockexchange));
  }

  /** Finds the instruments for {@link #fillEmptyHistoryquote}. */
  List<S> findEmptyHistoryquote(List<Integer> idsStockexchange) {
    return entityManager
        .createQuery("SELECT s FROM " + entityType.getSimpleName() + " s WHERE s.idConnectorHistory IS NOT NULL "
            + "AND s.retryHistoryLoad < ?1 AND NOT EXISTS (SELECT h FROM s.historyquoteList h)", entityType)
        .setParameter(1, globalparametersService.getMaxHistoryRetry()).getResultList().stream()
        .filter(s -> isOnExchange(s, idsStockexchange)).toList();
  }

  /**
   * Gets the list of securities/currencies that need partial history updates. Used by HistoryquoteThruGTNet to properly
   * integrate GTNet into the flow.
   *
   * @param idsStockexchange list of stock exchange IDs to filter by (null = all exchanges)
   * @return the corrected calendar for EOD date calculation, and the list of instruments needing updates
   */
  public PartialFillData<S> getPartialFillData(List<Integer> idsStockexchange) {
    final LocalDate currentDate = correctToDateForDayAfterUpdate(
        idsStockexchange == null || idsStockexchange.size() == 0);
    final List<SecurityCurrencyMaxHistoryquoteData<S>> historySecurityCurrencyList = historyquoteEntityAccess
        .getMaxHistoryquoteResult(globalparametersService.getMaxHistoryRetry(), this, idsStockexchange);
    return new PartialFillData<>(currentDate, historySecurityCurrencyList);
  }

  /**
   * Corrects date for day-after-update scenarios (Sunday/Monday adjustments). Exposed for decorator usage.
   */
  private LocalDate correctToDateForDayAfterUpdate(boolean adjustForDayAfterUpd) {
    LocalDate currentDate = LocalDate.now();
    if (adjustForDayAfterUpd
        && (currentDate.getDayOfWeek() == DayOfWeek.SUNDAY || currentDate.getDayOfWeek() == DayOfWeek.MONDAY)) {
      currentDate = currentDate.minusDays(currentDate.getDayOfWeek().getValue() % 7);
    }
    return currentDate;
  }

  /**
   * Data class holding partial fill information for decorator pattern support.
   */
  public static class PartialFillData<S extends Securitycurrency<S>> {
    private final LocalDate currentDate;
    private final List<SecurityCurrencyMaxHistoryquoteData<S>> historySecurityCurrencyList;

    public PartialFillData(LocalDate currentDate,
        List<SecurityCurrencyMaxHistoryquoteData<S>> historySecurityCurrencyList) {
      this.currentDate = currentDate;
      this.historySecurityCurrencyList = historySecurityCurrencyList;
    }

    public LocalDate getCurrentDate() {
      return currentDate;
    }

    public List<SecurityCurrencyMaxHistoryquoteData<S>> getHistorySecurityCurrencyList() {
      return historySecurityCurrencyList;
    }
  }

  private HistoryquoteDataChange createWithHistoryQuoteWithConnector(
      final ISecuritycurrencyService<S> securitycurrencyService, final S securitycurrency,
      final IFeedConnector feedConnector, final LocalDate fromDate, final LocalDate toDate, boolean needGapFiller)
      throws Exception {

    HistoryquoteDataChange hdc = new HistoryquoteDataChange(getCorrectedFromDate(securitycurrency, fromDate));
    hdc.toDateCalc = (toDate == null) ? LocalDate.now() : toDate;
    LocalDate correctedFromDateGapFill = securitycurrency instanceof Security
        ? getFirstGapFillByAfterLastRealEOD((Security) securitycurrency, needGapFiller, hdc.correctedFromDate)
        : hdc.correctedFromDate;

    hdc.historyquotes = historyquoteEntityAccess.getHistoryQuote(securitycurrency,
        substractSomeDays(
            correctedFromDateGapFill.isBefore(hdc.correctedFromDate) ? correctedFromDateGapFill : hdc.correctedFromDate,
            hdc.toDateCalc),
        hdc.toDateCalc, feedConnector);

    hdc.removeFromDate = removeFillGap(securitycurrency, hdc.historyquotes, needGapFiller, hdc.correctedFromDate,
        correctedFromDateGapFill);

    hdc.historyquotes = hdc.historyquotes.stream().parallel()
        .filter(historyquote -> hdc.removeFromDate != null || !historyquote.getDate().isBefore(hdc.correctedFromDate))
        .peek(h -> {
          h.setIdSecuritycurrency(securitycurrency.getIdSecuritycurrency());
          h.resetNonPositiveOhlcvToNull();
        }).collect(Collectors.toList());

    return hdc;

  }

  private LocalDate removeFillGap(final S securitycurrency, List<Historyquote> historyquotes, boolean needGapFiller,
      LocalDate correctedFromDate, LocalDate correctedFromDateGapFill) {
    boolean hasGapFillRemoved = needGapFiller && correctedFromDateGapFill.isBefore(correctedFromDate)
        && !historyquotes.isEmpty() && historyquotes.get(0).getDate().isBefore(correctedFromDate);
    return hasGapFillRemoved ? historyquotes.get(0).getDate() : null;
  }

  /**
   * For the area of the recent EOD gap previously felt by the system, there could now be one or more real EODs.
   * Therefore, the data back to the most recent real EOD is requested again by the connector.
   *
   * @param security
   * @param needGapFiller
   * @param toDateCalc
   * @return
   */
  private LocalDate getFirstGapFillByAfterLastRealEOD(Security security, boolean needGapFiller,
      LocalDate correctedFromDate) {
    if (needGapFiller && security.getHistoryquoteList() != null) {
      int i = security.getHistoryquoteList().size();
      do {
        i -= 1;
      } while (i > 0
          && security.getHistoryquoteList().get(i).getCreateType() == HistoryquoteCreateType.FILL_GAP_BY_CONNECTOR);
      if (i < security.getHistoryquoteList().size() - 1) {
        return security.getHistoryquoteList().get(i + 1).getDate();
      }
    }
    return correctedFromDate;
  }

  /**
   * Some data provider cause an error, if there is not minimum of days between the two dates. For this reason, some
   * days are subtract form the older date.
   *
   * @param fromDate
   * @param toDate
   * @return
   */
  private LocalDate substractSomeDays(final LocalDate fromDate, final LocalDate toDate) {
    LocalDate adjustedFromDate = fromDate;
    if (ChronoUnit.DAYS.between(toDate, LocalDate.now()) < 3) {
      final long daysBetweenFromTo = ChronoUnit.DAYS.between(adjustedFromDate, toDate);
      if (daysBetweenFromTo <= 2) {
        adjustedFromDate = adjustedFromDate.minusDays(5);
      }
    }
    return adjustedFromDate;
  }

  @Override
  public HistoryquoteQualityHead getHistoryquoteQualityHead(HistoryquoteQualityGrouped groupedBy,
      SecurityJpaRepository securityJpaRepository, MessageSource messages) {

    Optional<Globalparameters> globalparameters = globalparametersService
        .getGlobalparametersByProperty(GlobalParamKeyDefault.GLOB_KEY_HISTORYQUOTE_QUALITY_UPDATE_DATE);

    HistoryquoteQualityHead historyquoteQualityHead = new HistoryquoteQualityHead("head",
        globalparameters.isPresent() ? globalparameters.get().getPropertyDate() : null);
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Locale userLocale = user.createAndGetJavaLocale();
    String[] groupValues = new String[3];

    try (Stream<IHistoryquoteQualityFlat> hqfStream = groupedBy == HistoryquoteQualityGrouped.CONNECTOR_GROUPED
        ? securityJpaRepository.getHistoryquoteQualityConnectorFlat()
        : securityJpaRepository.getHistoryquoteQualityStockexchangeFlat()) {
      hqfStream.forEach(historyquoteQualityFlat -> {
        boolean isConnectGroup = groupedBy == HistoryquoteQualityGrouped.CONNECTOR_GROUPED;
        String readableName = null;
        String readableNamePrefix = "";
        IFeedConnector ifeedConnector = ConnectorHelper.getConnectorByConnectorId(this.feedConnectorbeans,
            historyquoteQualityFlat.getIdConnectorHistory(), IFeedConnector.FeedSupport.FS_HISTORY);
        if (ifeedConnector == null) {
          ifeedConnector = ConnectorHelper.getConnectorByConnectorId(this.feedConnectorbeans,
              historyquoteQualityFlat.getIdConnectorHistory(), IFeedConnector.FeedSupport.FS_INTRA);
          readableNamePrefix = "† - ";
        }
        readableName = ifeedConnector == null ? "†" : readableNamePrefix + ifeedConnector.getReadableName();

        groupValues[0] = isConnectGroup ? readableName : historyquoteQualityFlat.getStockexchangeName();
        groupValues[1] = isConnectGroup ? historyquoteQualityFlat.getStockexchangeName() : readableName;
        groupValues[2] = messages.getMessage(
            AssetclassType.getAssetClassTypeByValue(historyquoteQualityFlat.getCategoryType()).name(), null,
            userLocale);
        groupValues[2] = groupValues[2] + " / "
            + messages.getMessage(SpecialInvestmentInstruments
                .getSpecialInvestmentInstrumentsByValue(historyquoteQualityFlat.getSpecialInvestmentInstrument())
                .name(), null, userLocale);
        historyquoteQualityHead.addHistoryquoteQualityFlat(historyquoteQualityFlat, groupValues, 0, isConnectGroup);
      });
    }
    return historyquoteQualityHead;
  }

  private static class HistoryquoteDataChange {
    public LocalDate correctedFromDate;
    public LocalDate toDateCalc;
    public List<Historyquote> historyquotes;
    public LocalDate removeFromDate;

    public HistoryquoteDataChange(LocalDate correctedFromDate) {
      this.correctedFromDate = correctedFromDate;
    }
  }
}
