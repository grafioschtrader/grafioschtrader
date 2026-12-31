package grafioschtrader.repository;

import java.lang.reflect.InvocationTargetException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

import org.apache.commons.beanutils.BeanUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.BaseConstants;
import grafiosch.common.ClientClock;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.GlobalConstants;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.connector.ConnectorHelper;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.yahoo.YahooHelper;
import grafioschtrader.defect.DefectField;
import grafioschtrader.dto.AnnualisedPerformance;
import grafioschtrader.dto.InstrumentStatisticsResult;
import grafioschtrader.dto.SeasonalReturnsResult;
import grafioschtrader.dto.StatisticsSummary;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityDerivedLink;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.UDFMetadataSecurity;
import grafioschtrader.entities.WatchlistIndicatorColumn;
import grafioschtrader.instrument.SpinOffHistoryBasisService;
import grafioschtrader.instrument.SpinOffProviderAdjustment;
import grafioschtrader.priceupdate.ThruCalculationHelper;
import grafioschtrader.priceupdate.historyquote.BaseHistoryquoteThru;
import grafioschtrader.priceupdate.historyquote.HistoryquoteThruCalculation;
import grafioschtrader.priceupdate.historyquote.HistoryquoteThruConnector;
import grafioschtrader.priceupdate.historyquote.HistoryquoteThruGTNet;
import grafioschtrader.priceupdate.historyquote.IHistoryquoteLoad;
import grafioschtrader.priceupdate.historyquote.PriceCurrencyDetector;
import grafioschtrader.priceupdate.historyquote.SecurityCurrencyMaxHistoryquoteData;
import grafioschtrader.priceupdate.intraday.IIntradayLoad;
import grafioschtrader.priceupdate.intraday.IntradayDerivedDependencyUpdater;
import grafioschtrader.priceupdate.intraday.IntradayThruCalculation;
import grafioschtrader.priceupdate.intraday.IntradayThruConnector;
import grafioschtrader.reports.IndicatorBatch;
import grafioschtrader.reports.InstrumentStatisticsSummary;
import grafioschtrader.reports.SeasonalReturnsReport;
import grafioschtrader.reports.WatchlistIndicatorReport;
import grafioschtrader.reportviews.historyquotequality.HistoryquoteQualityGrouped;
import grafioschtrader.reportviews.historyquotequality.HistoryquoteQualityHead;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.reportviews.securitycurrency.ISecurityDataProviderUrls;
import grafioschtrader.reportviews.securitycurrency.SecurityDataProviderUrls;
import grafioschtrader.reportviews.securitycurrency.SecuritycurrencyIndicatorGroup.IndicatorCell;
import grafioschtrader.reportviews.securitycurrency.SecuritycurrencyPosition;
import grafioschtrader.repository.SecurityJpaRepository.SplitAdjustedHistoryquotes;
import grafioschtrader.repository.SecurityJpaRepository.SplitAdjustedHistoryquotesResult;
import grafioschtrader.rest.RequestGTMappings;
import grafioschtrader.search.AdvancedSearchCriterion;
import grafioschtrader.search.AdvancedSearchField;
import grafioschtrader.search.AdvancedSearchMatcher;
import grafioschtrader.search.AdvancedSearchResult;
import grafioschtrader.search.AdvancedSearchValueType;
import grafioschtrader.search.SecuritySearchBuilder;
import grafioschtrader.search.SecuritycurrencySearch;
import grafioschtrader.sector.SectorConfigService;
import grafioschtrader.service.AdvancedSearchFieldService;
import grafioschtrader.service.AdvancedSearchFieldService.ResolvedField;
import grafioschtrader.service.GTNetHistoryquoteService;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.HistoryquotePeriodCreateType;
import grafioschtrader.types.IndicatorCellStatus;
import grafioschtrader.types.SeasonalPeriodType;
import grafioschtrader.types.TaskTypeExtended;
import jakarta.annotation.PostConstruct;

public class SecurityJpaRepositoryImpl extends SecuritycurrencyService<Security, SecurityPositionSummary>
    implements IPositionCloseOnLatestPrice<Security, SecurityPositionSummary>, SecurityJpaRepositoryCustom {

  private static final Logger log = LoggerFactory.getLogger(SecurityJpaRepositoryImpl.class);

  /** Upper bound for a user supplied name pattern, long enough for any sensible search. */
  private static final int MAX_NAME_REGEX_LENGTH = 200;

  private IHistoryquoteLoad<Security> historyquoteThruCalculation;
  private IIntradayLoad<Security> intradayThruCalculation;
  private IntradayDerivedDependencyUpdater intradayDerivedDependencyUpdater;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  protected CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  protected StockexchangeJpaRepository stockexchangeJpaRepository;

  @Autowired
  private SecurityDerivedLinkJpaRepository securityDerivedLinkJpaRepository;

  @Autowired
  private HistoryquotePeriodJpaRepository historyquotePeriodJpaRepository;

  @Autowired
  private TenantJpaRepository tenantJpaRepository;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private MessageSource messages;

  @Autowired
  protected JdbcTemplate jdbcTemplate;

  @Autowired
  private GTNetHistoryquoteService gtNetHistoryquoteService;

  @Autowired
  private GenericConnectorEndpointJpaRepository genericConnectorEndpointJpaRepository;

  @Autowired
  private grafioschtrader.service.AlgoAlarmEvaluationService algoAlarmEvaluationService;

  @Autowired
  private grafioschtrader.service.RiskFreeRateService riskFreeRateService;

  @Autowired
  private SecuritysplitJpaRepository securitysplitJpaRepository;

  @Autowired
  private HistoryquoteLegacyJpaRepository historyquoteLegacyJpaRepository;

  @Autowired
  private PriceCurrencyDetector priceCurrencyDetector;

  @Autowired
  private AdvancedSearchFieldService advancedSearchFieldService;

  /** Lazy, because the service reads repositories whose implementations read this repository. */
  @Autowired
  @Lazy
  private SpinOffHistoryBasisService spinOffHistoryBasisService;

  @Autowired
  @Lazy
  private SpinOffProviderAdjustment spinOffProviderAdjustment;

  @Autowired
  private SecurityActionJpaRepository securityActionJpaRepository;

  /** Lazy, because the report reads this repository as well. */
  @Autowired
  @Lazy
  private WatchlistIndicatorReport watchlistIndicatorReport;

  @Autowired
  private DividendJpaRepository dividendJpaRepository;

  @Autowired
  private SecurityFundamentalJpaRepository securityFundamentalJpaRepository;

  @Autowired
  private FeatureConfig featureConfig;

  @Autowired
  @Lazy
  private SectorConfigService sectorConfigService;

  @Autowired
  @Lazy
  private SecurityActionHintService securityActionHintService;

  @Autowired
  private InstrumentLogoJpaRepository instrumentLogoJpaRepository;

  // Circular Dependency -> Lazy
  private HoldSecurityaccountSecurityJpaRepository holdSecurityaccountSecurityRepository;

  @Autowired
  public void setHoldSecurityaccountSecurityRepository(
      @Lazy final HoldSecurityaccountSecurityJpaRepository holdSecurityaccountSecurityRepository) {
    this.holdSecurityaccountSecurityRepository = holdSecurityaccountSecurityRepository;
  }

  @PostConstruct
  private void postConstruct() {
    HistoryquoteThruConnector<Security> connectorThru = new HistoryquoteThruConnector<>(entityManager,
        globalparametersService, feedConnectorbeans, this, Security.class, genericConnectorEndpointJpaRepository);
    historyquoteThruConnector = new HistoryquoteThruGTNet<>(connectorThru, gtNetHistoryquoteService,
        globalparametersJpaRepository, globalparametersService, securityJpaRepository);
    historyquoteThruCalculation = new HistoryquoteThruCalculation<>(securityJpaRepository, historyquoteJpaRepository,
        securityDerivedLinkJpaRepository, globalparametersService, this);
    intradayThruConnector = new IntradayThruConnector<>(securityJpaRepository, globalparametersService,
        feedConnectorbeans, this, genericConnectorEndpointJpaRepository);
    IntradayThruCalculation<Security> calculation = new IntradayThruCalculation<>(globalparametersService,
        securityJpaRepository, securityDerivedLinkJpaRepository);
    intradayThruCalculation = calculation;
    intradayDerivedDependencyUpdater = new IntradayDerivedDependencyUpdater(intradayThruConnector, calculation,
        securityJpaRepository, currencypairJpaRepository, securityDerivedLinkJpaRepository);
  }

  ////////////////////////////////////////////////////////////////
  // Historical prices
  ////////////////////////////////////////////////////////////////

  @Override
  public List<Security> catchAllUpSecurityHistoryquote(List<Integer> idsStockexchange) {
    List<Security> securities = historyquoteThruConnector.catchAllUpSecuritycurrencyHistoryquote(idsStockexchange);
    securities.addAll(historyquoteThruCalculation.catchAllUpSecuritycurrencyHistoryquote(null));
    if (idsStockexchange == null || idsStockexchange.isEmpty()) {
      stockexchangeJpaRepository.updateHistoricalUpdateWithNowForAll();
    } else {
      stockexchangeJpaRepository.updateHistoricalUpdateWithNowByIdsStockexchange(idsStockexchange);
    }
    return securities;
  }

  @Override
  public void reloadAsyncFullHistoryquote(Security securitycurrency) {
    historyquoteThruConnector.reloadAsyncFullHistoryquote(securityServiceAsyncExectuion, this, securitycurrency);
  }

  @Override
  public void reloadAsyncFullHistoryquoteExternal(Integer idSecuritycurrency) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    final Security security = securityJpaRepository.getReferenceById(idSecuritycurrency);
    if (!UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, security)) {
      throw new SecurityException(BaseConstants.LIMIT_SECURITY_BREACH);
    }
    historyquoteThruConnector.reloadAsyncFullHistoryquote(securityServiceAsyncExectuion, this, security);
  }

  @Override
  public List<Security> tryUpToDateHistoricalDataWhenRetryHistoryLoadGreaterThan0(Integer idTenant,
      Integer idWatchlist) {
    return historyquoteThruConnector.fillHistoryquoteForSecuritiesCurrencies(
        securityJpaRepository.findByIdTenantAndIdWatchlistWhenRetryHistroyGreaterThan0(idTenant, idWatchlist),
        LocalDate.now());
  }

  @Override
  @Transactional
  public HistoryquoteQualityHead getHistoryquoteQualityHead(HistoryquoteQualityGrouped groupedBy) {
    return this.historyquoteThruConnector.getHistoryquoteQualityHead(groupedBy, securityJpaRepository, messages);
  }

  /// call back for historyquoteThruConnector
  /////////////////////////////////////////////
  @Override
  public List<Historyquote> getHistoryQuote(final Security security, final LocalDate fromDate, final LocalDate toDate,
      final IFeedConnector feedConnector) throws Exception {
    // The one place where connector quotes of a full or incremental load enter GT; getDataByConnnector delegates here.
    return spinOffProviderAdjustment.revert(security, feedConnector.getEodSecurityHistory(security, fromDate, toDate),
        feedConnector);
  }

  @Override
  protected void beforeFullHistoryReload(Security security) {
    if (security != null && !security.isDerivedInstrument()) {
      spinOffHistoryBasisService.decide(security);
    }
  }

  /**
   * Drops the quotes a GTNet peer supplies for a spin-off parent dated before the latest action date of its recorded
   * spin-offs. Whether the peer's series is adjusted for the event is unknown, so those dates are filled by the
   * connector only.
   */
  @Override
  public List<Historyquote> acceptPeerHistoryquotes(Security security, List<Historyquote> historyquotes) {
    if (security == null || security.getIdSecuritycurrency() == null || historyquotes.isEmpty()) {
      return historyquotes;
    }
    List<SecurityAction> spinOffs = securityActionJpaRepository.findSpinOffsOfParent(security.getIdSecuritycurrency());
    if (spinOffs.isEmpty()) {
      return historyquotes;
    }
    LocalDate latestActionDate = spinOffs.getLast().getActionDate();
    return historyquotes.stream().filter(hq -> !hq.getDate().isBefore(latestActionDate)).toList();
  }

  @Override
  @Transactional
  @Modifying
  public Security rebuildSecurityCurrencypairHisotry(Security security) {
    if (security != null && !security.isDerivedInstrument()) {
      beforeFullHistoryReload(security);
      historyquoteLegacyJpaRepository.copyLiveToLegacy(security.getIdSecuritycurrency(), LocalDate.now());
    }
    historyquoteJpaRepository.removeAllSecurityHistoryquote(security.getIdSecuritycurrency());
    Security rebuilt = getHistorquoteLoad(security).createHistoryQuotesAndSave(securityJpaRepository, security, null,
        null);
    supplementFromShadow(rebuilt);
    enqueueCalendarUpdateWhenCalendarIndex(security.getIdSecuritycurrency());
    return rebuilt;
  }

  @Override
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  @Modifying
  public Security catchUpSecurityCurrencypairHisotry(Security security, final LocalDate fromDate,
      final LocalDate toDate) {
    security = securityJpaRepository.findByIdSecuritycurrency(security.getIdSecuritycurrency());
    Security caughtUp = getHistorquoteLoad(security).createHistoryQuotesAndSave(securityJpaRepository, security,
        fromDate, toDate);
    supplementFromShadow(caughtUp);
    return caughtUp;
  }

  /**
   * Archives every existing historyquote row of the given security into historyquote_legacy if the save changed
   * id_connector_history, url_history_extend or the stock exchange. Runs synchronously inside the save transaction so
   * the archive is committed before the async wipe task ({@code SECURITY_LOAD_HISTORICAL_INTRA_PRICE_DATA}) fires.
   */
  private void archivePreviousHistoryIfConnectorChanged(Security security, Security securityBefore) {
    if (securityBefore == null || security.isDerivedInstrument()) {
      return;
    }
    if (!isHistoryAccessChanged(security, securityBefore)) {
      return;
    }
    historyquoteLegacyJpaRepository.copyLiveToLegacy(security.getIdSecuritycurrency(), LocalDate.now());
  }

  /**
   * After a connector-driven historyquote load, supplement the live table with archived rows the new connector did not
   * cover. Shadow OHLC is adjusted for any splits that occurred after the row's transfer_date so live ends up on a
   * single consistent adjustment basis: prices are divided by the post-archival factor (a 2:1 split halves pre-split
   * prices on the new basis); volume is multiplied (share count doubled).
   *
   * Shadow lifecycle (per user's design): - If findLegacyMissingInLive returns empty at entry, the new connector
   * independently covers every shadow date with real (non-filler) data. The shadow is redundant and is dropped here.
   * Safe because no insertion follows. - If it returns rows, the shadow is actively contributing data. The shadow is
   * kept intact even after the merge: post-supplement we cannot distinguish "row came from the new connector" from "row
   * was supplemented from the shadow itself" (both end up with create_type = 0), so any deletion in that case would
   * erase the only remaining record of where the pre-connector-switch data originated. The user retires the shadow
   * manually via the Issue #199 "Delete all legacy" UI when satisfied the new connector is enough. - If the shadow is
   * in another currency than the new prices, nothing is merged: the connector was changed because of that, and the
   * prices of a few holidays would otherwise come back in the wrong currency. The shadow is kept.
   */
  private void supplementFromShadow(Security security) {
    if (security == null || security.isDerivedInstrument()) {
      return;
    }
    Integer idSec = security.getIdSecuritycurrency();
    List<grafioschtrader.dto.IShadowRow> shadowRows = historyquoteLegacyJpaRepository.findLegacyMissingInLive(idSec);
    if (shadowRows.isEmpty()) {
      historyquoteLegacyJpaRepository.deleteLegacyByIdSecuritycurrency(idSec);
      return;
    }
    List<Securitysplit> splits = securitysplitJpaRepository.findByIdSecuritycurrencyOrderBySplitDateAsc(idSec);
    Optional<String> otherCurrency = findCurrencyOfShadow(security, splits);
    if (otherCurrency.isPresent()) {
      log.info("The archived prices of security {} are not merged, they are in {} and not in {}", idSec,
          otherCurrency.get(), security.getCurrency());
      return;
    }
    for (grafioschtrader.dto.IShadowRow row : shadowRows) {
      double postFactor = Securitysplit.calcSplitFatorForFromDate(splits, row.getTransferDate());
      double close = row.getClose() / postFactor;
      Double open = row.getOpen() == null ? null : row.getOpen() / postFactor;
      Double high = row.getHigh() == null ? null : row.getHigh() / postFactor;
      Double low = row.getLow() == null ? null : row.getLow() / postFactor;
      Long volume = row.getVolume() == null ? null : Math.round(row.getVolume() * postFactor);
      historyquoteLegacyJpaRepository.insertLegacyIntoLive(idSec, row.getDate(), close, open, high, low, volume,
          row.getCreateType());
    }
  }

  /** The currency of the archived prices, empty when it is the one of the security or cannot be told. */
  private Optional<String> findCurrencyOfShadow(Security security, List<Securitysplit> splits) {
    Integer idSec = security.getIdSecuritycurrency();
    NavigableMap<LocalDate, Double> archived = new TreeMap<>();
    historyquoteLegacyJpaRepository.findByIdSecuritycurrencyOrderByDateDesc(idSec).forEach(row -> archived
        .put(row.getDate(), row.getClose() / Securitysplit.calcSplitFatorForFromDate(splits, row.getTransferDate())));
    NavigableMap<LocalDate, Double> live = new TreeMap<>();
    historyquoteJpaRepository
        .getByIdSecuritycurrencyAndCreateTypeNotOrderByDate(idSec,
            HistoryquoteCreateType.FILL_GAP_BY_CONNECTOR.getValue())
        .forEach(quote -> live.put(quote.getDate(), quote.getClose()));
    return priceCurrencyDetector.currencyOf(archived, security.getCurrency()).apply(live);
  }

  /**
   * Service-level entry point used by {@link SecurityServiceAsyncExectuion}. Loads the Security by id and delegates to
   * the existing private overload. The private overload already guards on null / derived instrument, so no duplicate
   * guard is needed here.
   */
  @Override
  protected void supplementFromShadow(Integer idSecuritycurrency) {
    if (idSecuritycurrency == null) {
      return;
    }
    supplementFromShadow(securityJpaRepository.findByIdSecuritycurrency(idSecuritycurrency));
    enqueueCalendarUpdateWhenCalendarIndex(idSecuritycurrency);
  }

  /**
   * Schedules a rebuild of the trading calendar when the reloaded security is the index a stock exchange derives its
   * trading days from. Called from the two paths which wipe and reload the complete history of a security, that is
   * {@link #rebuildSecurityCurrencypairHisotry(Security)} and the asynchronous reload through
   * {@link SecurityServiceAsyncExectuion#asyncLoadHistoryIntraData}. The trading days derived from the discarded price
   * data would otherwise stay in place until the next weekly calendar run. The daily catch up of the history is
   * deliberately not covered, because it only appends the most recent days.
   *
   * @param idSecuritycurrency the ID of the security whose history was reloaded
   */
  private void enqueueCalendarUpdateWhenCalendarIndex(Integer idSecuritycurrency) {
    if (!stockexchangeJpaRepository.findByIdIndexUpdCalendar(idSecuritycurrency).isEmpty()) {
      taskDataChangeJpaRepository.save(
          new TaskDataChange(TaskTypeExtended.CREATE_STOCK_EXCHANGE_CALENDAR_BY_INDEX, TaskDataExecPriority.PRIO_LOW,
              LocalDateTime.now().plusMinutes(5), idSecuritycurrency, Security.class.getSimpleName()));
    }
  }

  @Override
  public List<SecurityCurrencyMaxHistoryquoteData<Security>> findGTNetFallbackBandInstruments(short connectorCap,
      short absoluteCap) {
    return securityJpaRepository.findRetryExhaustedGTNetEnabled(connectorCap, absoluteCap);
  }

  @Override
  protected boolean historyNeedToBeReloaded(final Security securityCurrencyChanged, final Security targetSecurity) {
    if (!securityCurrencyChanged.getActiveToDate().isAfter(ClientClock.today())) {
      return false;
    }
    if (securityCurrencyChanged.isDerivedInstrument()) {
      return hasDerivedFieldsChanged(securityCurrencyChanged, targetSecurity)
          || activeFromDateWasSetToOlder(securityCurrencyChanged, targetSecurity);
    } else {
      return isHistoryAccessChanged(securityCurrencyChanged, targetSecurity)
          || activeFromDateWasSetToOlder(securityCurrencyChanged, targetSecurity);
    }
  }

  /**
   * Whether the prices come from somewhere else: from another connector or address, or with the same ones from another
   * stock exchange. A connector such as Xetra derives the source from the exchange, so its address can stay the same.
   */
  private boolean isHistoryAccessChanged(Security changed, Security existing) {
    return !Objects.equals(changed.getIdConnectorHistory(), existing.getIdConnectorHistory())
        || !Objects.equals(changed.getUrlHistoryExtend(), existing.getUrlHistoryExtend())
        || changed.getIdConnectorHistory() != null && isStockexchangeChanged(changed, existing);
  }

  private static boolean isStockexchangeChanged(Security changed, Security existing) {
    return !Objects.equals(changed.getStockexchange().getIdStockexchange(),
        existing.getStockexchange().getIdStockexchange());
  }

  /** The prices depend on the stock exchange, the dividends and splits do not. */
  @Override
  protected boolean isAccessChanged(DefectField field, Security changed, Security existing) {
    return super.isAccessChanged(field, changed, existing)
        || (field == DefectField.ID_CONNECTOR_HISTORY || field == DefectField.ID_CONNECTOR_INTRA)
            && field.getValue(changed) != null && isStockexchangeChanged(changed, existing);
  }

  /**
   * Checks if the active from date was set to an earlier date than the existing security. Used to determine if history
   * data needs to be reloaded when the active period is extended backwards.
   *
   * @param securityCurrencyChanged the security with potential changes
   * @param targetSecurity          the original security to compare against
   * @return true if active from date was moved to an earlier date, false otherwise
   */
  private boolean activeFromDateWasSetToOlder(final Security securityCurrencyChanged, final Security targetSecurity) {
    return securityCurrencyChanged.getActiveFromDate().isBefore(targetSecurity.getActiveFromDate());
  }

  /**
   * Checks if the derived fields of a security have changed between two instances. Derived fields include formula, the
   * base linked security/currency ID, and the set of security derived links.
   *
   * @param securityCurrencyChanged The security instance with potential changes.
   * @param targetSecurity          The original security instance to compare against.
   * @return {@code true} if any of the derived fields have changed, {@code false} otherwise.
   */
  private boolean hasDerivedFieldsChanged(final Security securityCurrencyChanged, final Security targetSecurity) {
    boolean isEqual = Objects.equals(securityCurrencyChanged.getFormulaPrices(), targetSecurity.getFormulaPrices())
        && Objects.equals(securityCurrencyChanged.getIdLinkSecuritycurrency(),
            targetSecurity.getIdLinkSecuritycurrency())
        && securityCurrencyChanged.getSecurityDerivedLinks().length == targetSecurity.getSecurityDerivedLinks().length;

    Arrays.sort(securityCurrencyChanged.getSecurityDerivedLinks(),
        Comparator.comparingInt(SecurityDerivedLink::getIdLinkSecuritycurrency));
    Arrays.sort(targetSecurity.getSecurityDerivedLinks(),
        Comparator.comparingInt(SecurityDerivedLink::getIdLinkSecuritycurrency));

    for (int i = 0; isEqual && i < securityCurrencyChanged.getSecurityDerivedLinks().length; i++) {
      isEqual = securityCurrencyChanged.getSecurityDerivedLinks()[i]
          .equals(targetSecurity.getSecurityDerivedLinks()[i]);
    }
    return !isEqual;
  }

  @Override
  public void setDividendDownloadLink(SecuritycurrencyPosition<Security> securitycurrencyPosition) {
    setDividendDownloadLink(securitycurrencyPosition.securitycurrency, securitycurrencyPosition);
  }

  @Override
  public void setDividendDownloadLink(Security security, ISecurityDataProviderUrls urlHolder) {
    if (security.getIdConnectorDividend() != null) {
      IFeedConnector feedConnector = ConnectorHelper.getConnectorByConnectorId(feedConnectorbeans,
          security.getIdConnectorDividend(), IFeedConnector.FeedSupport.FS_DIVIDEND);
      urlHolder.setDividendUrl(ConnectorHelper.canAccessConnectorApiKey(feedConnector)
          ? feedConnector.getDividendHistoricalDownloadLink(security)
          : getDownlinkDivSplitWithApiKey(security, true));
    }
  }

  @Override
  public void setSplitDownloadLink(SecuritycurrencyPosition<Security> securitycurrencyPosition) {
    setSplitDownloadLink(securitycurrencyPosition.securitycurrency, securitycurrencyPosition);
  }

  @Override
  public void setSplitDownloadLink(Security security, ISecurityDataProviderUrls urlHolder) {
    if (security.getIdConnectorSplit() != null) {
      IFeedConnector feedConnector = ConnectorHelper.getConnectorByConnectorId(feedConnectorbeans,
          security.getIdConnectorSplit(), IFeedConnector.FeedSupport.FS_SPLIT);
      // A configured source can become unavailable after its API key is removed.
      if (feedConnector == null) {
        urlHolder.setSplitUrl(null);
        return;
      }
      urlHolder.setSplitUrl(ConnectorHelper.canAccessConnectorApiKey(feedConnector)
          ? feedConnector.getSplitHistoricalDownloadLink(security)
          : getDownlinkDivSplitWithApiKey(security, false));
    }
  }

  @Override
  public SecurityDataProviderUrls getDataProviderUrls(Integer idSecuritycurrency) {
    Security security = securityJpaRepository.getReferenceById(idSecuritycurrency);
    SecurityDataProviderUrls urls = new SecurityDataProviderUrls();
    setSecuritycurrencyHistoricalDownloadLink(security, urls);
    setSecuritycurrencyIntradayDownloadLink(security, urls);
    setDividendDownloadLink(security, urls);
    setSplitDownloadLink(security, urls);
    return urls;
  }

  /**
   * The URL for accessing data providers with an API key cannot be returned to unauthorized users. Therefore, this
   * method returns a link to this backend. The backend can then use this link to execute the request with the provider
   * itself and return the result to the frontend. This is used to handle links for dividend and split data.
   *
   * @param security The security which download link is required
   * @param isDiv    true for dividend data and false for stock split data * @return A String representing a relative
   *                 URL that redirects the request through the backend to the appropriate data provider, ensuring API
   *                 keys are not exposed.
   */
  public String getDownlinkDivSplitWithApiKey(Security security, boolean isDiv) {
    return GlobalConstants.PREFIX_FOR_DOWNLOAD_REDIRECT_TO_BACKEND + RequestGTMappings.WATCHLIST_MAP
        + RequestGTMappings.SECURITY_DATAPROVIDER_DIV_SPLIT_HISTORICAL_RESPONSE + security.getIdSecuritycurrency()
        + "?isDiv=" + isDiv;
  }

  @Override
  protected IHistoryquoteLoad<Security> getHistorquoteLoad(Security security) {
    return security.isDerivedInstrument() ? historyquoteThruCalculation : historyquoteThruConnector;
  }

  @Override
  public String getDataProviderResponseForUser(final Integer idSecuritycurrency, final boolean isIntraday) {
    ConnectorData<Security> ct = getConnectorData(idSecuritycurrency, isIntraday, securityJpaRepository);
    return ct.feedConnector
        .getContentOfPageRequest(isIntraday ? ct.feedConnector.getSecurityIntradayDownloadLink(ct.securitycurrency)
            : ct.feedConnector.getSecurityHistoricalDownloadLink(ct.securitycurrency));
  }

  @Override
  public String getDataProviderLinkForUser(final Integer idSecuritycurrency, final boolean isIntraday) {
    ConnectorData<Security> ct = getConnectorData(idSecuritycurrency, isIntraday, securityJpaRepository);
    return isIntraday ? intradayThruConnector.createDownloadLink(ct.securitycurrency, ct.feedConnector)
        : historyquoteThruConnector.createDownloadLink(ct.securitycurrency, ct.feedConnector);
  }

  @Override
  public String getDivSplitProviderResponseForUser(final Integer idSecuritycurrency, final boolean isDiv) {
    Security security = securityJpaRepository.getReferenceById(idSecuritycurrency);
    IFeedConnector feedConnector = ConnectorHelper.getConnectorByConnectorId(feedConnectorbeans,
        security.getIdConnectorDividend(),
        isDiv ? IFeedConnector.FeedSupport.FS_DIVIDEND : IFeedConnector.FeedSupport.FS_SPLIT);
    return feedConnector.getContentOfPageRequest(isDiv ? feedConnector.getDividendHistoricalDownloadLink(security)
        : feedConnector.getSplitHistoricalDownloadLink(security));
  }

  ////////////////////////////////////////////////////////////////
  // Intraday prices
  ////////////////////////////////////////////////////////////////

  @Override
  public void updateAllLastPrices() {
    List<Security> securities = securityJpaRepository.findAll();
    LocalDate now = LocalDate.now();
    // Every derived security is part of the list, and the currency pairs were updated just before by the monitor
    // task, so the linked instruments need no extra update; only the order of chained derived securities matters.
    List<Security> updatedSecurities = intradayDerivedDependencyUpdater.updateLastPrices(securities.stream()
        .filter(s -> s.isDerivedInstrument() || !now.isAfter(s.getActiveToDate())
            && !now.isBefore(s.getActiveFromDate())
            && s.getRetryIntraLoad() < globalparametersService.getMaxIntraRetry() && s.getIdConnectorIntra() != null)
        .collect(Collectors.toList()), List.of(), false, true);
    // Tier 1: evaluate simple alerts on freshly updated securities
    algoAlarmEvaluationService.evaluateSimpleAlerts(updatedSecurities);
  }

  @Override
  public List<Security> updateLastPriceByList(List<Security> securities) {
    return updateLastPriceByList(securities, List.of());
  }

  @Override
  public List<Security> updateLastPriceByList(List<Security> securities,
      Collection<? extends Securitycurrency<?>> refreshedInstruments) {
    return intradayDerivedDependencyUpdater.updateLastPrices(securities, refreshedInstruments, true, false);
  }

  @Override
  protected Security updateLastPriceSecurityCurrency(final Security security, final short maxIntraRetry,
      final int scIntradayUpdateTimeout) {
    return getIntradayLoad(security).updateLastPriceSecurityCurrency(security, maxIntraRetry, scIntradayUpdateTimeout);
  }

  /// call back for intradayThruConnector
  /////////////////////////////////////////////
  @Override
  public void updateIntraSecurityCurrency(final Security securitycurrency, final IFeedConnector feedConcector)
      throws Exception {
    feedConcector.updateSecurityLastPrice(securitycurrency);
  }

  @Override
  public List<Security> updateIntraSecurityCurrencies(final List<Security> securities,
      final IFeedConnector feedConnector) throws Exception {
    return feedConnector.updateSecuritiesLastPrice(securities);
  }

  protected IIntradayLoad<Security> getIntradayLoad(Security security) {
    return security.isDerivedInstrument() ? intradayThruCalculation : intradayThruConnector;
  }

  ////////////////////////////////////////////////////////////////
  // General procedures
  ////////////////////////////////////////////////////////////////
  @Override
  public SecurityCurrencypairJpaRepository<Security> getJpaRepository() {
    return securityJpaRepository;
  }

  @Override
  public void calculatePositionClose(final SecurityPositionSummary securityPositionSummary, final Double lastPrice) {
    securityPositionSummary.calcGainLossByPrice(lastPrice);
  }

  @Override
  public List<SecurityPositionSummary> processOpenPositionsWithActualPrice(final LocalDate untilDate,
      final Map<Security, SecurityPositionSummary> summarySecurityMap) {

    final List<SecurityPositionSummary> securityPositionSummaryList = summarySecurityMap.entrySet().stream()
        .filter(map -> map.getValue().units != 0).map(map -> map.getValue()).collect(Collectors.toList());
    if (!securityPositionSummaryList.isEmpty()) {
      this.securityJpaRepository.calcGainLossBasedOnDateOrNewestPrice(securityPositionSummaryList, untilDate);
    }
    return securityPositionSummaryList;
  }

  @Override
  public void calcGainLossBasedOnDateOrNewestPrice(final List<SecurityPositionSummary> securitycurrencyPositionSummary,
      final LocalDate untilDate) {
    super.calcGainLossBasedOnDateOrNewestPrice(securitycurrencyPositionSummary, this, untilDate);
  }

  @Override
  public List<SecurityCurrencyMaxHistoryquoteData<Security>> getMaxHistoryquoteResult(final short maxHistoryRetry,
      BaseHistoryquoteThru<Security> baseHistoryquoteThru, List<Integer> idsStockexchange) {
    if (baseHistoryquoteThru instanceof HistoryquoteThruCalculation) {
      return securityJpaRepository.getMaxHistoryquoteWithCalculation(maxHistoryRetry);
    } else {
      return idsStockexchange != null && idsStockexchange.size() > 0
          ? securityJpaRepository.getMaxHistoryquoteWithConnectorForExchange(maxHistoryRetry, idsStockexchange)
          : securityJpaRepository.getMaxHistoryquoteWithConnector(maxHistoryRetry);
    }
  }

  @Override
  public List<Security> searchByCriteria(final SecuritycurrencySearch securitycurrencySearch) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return searchBuilderWithExclusion(null, null, securitycurrencySearch, user.getIdTenant());
  }

  @Override
  public List<Security> searchBuilderWithExclusion(final Integer idWatchlist, Integer idCorrelationSet,
      final SecuritycurrencySearch securitycurrencySearch, final Integer idTenant) {
    return searchWithAdvancedCriteria(idWatchlist, idCorrelationSet, securitycurrencySearch, idTenant).securities();
  }

  @Override
  public AdvancedSearchResult searchWithAdvancedCriteria(final Integer idWatchlist, Integer idCorrelationSet,
      final SecuritycurrencySearch securitycurrencySearch, final Integer idTenant) {
    if (securitycurrencySearch.getAssetclassType() == AssetclassType.CURRENCY_PAIR) {
      return AdvancedSearchResult.of(Collections.emptyList());
    }
    checkNameRegex(securitycurrencySearch);
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    final List<AppliedCriterion> applied = appliedCriteria(securitycurrencySearch, user);
    final Map<Integer, Map<String, Object>> values = new HashMap<>();
    List<Integer> idSecurityList = null;
    if (securitycurrencySearch.getWithHoldings()) {
      idSecurityList = this.holdSecurityaccountSecurityRepository.getIdSecurityByIdTenantWithHoldings(idTenant);
    }
    final List<AppliedCriterion> udfCriteria = applied.stream().filter(a -> a.resolved().udf() != null).toList();
    if (!udfCriteria.isEmpty()) {
      final Set<Integer> ids = udfMatches(udfCriteria, values);
      if (idSecurityList != null) {
        ids.retainAll(idSecurityList);
      }
      if (ids.isEmpty()) {
        return AdvancedSearchResult.of(Collections.emptyList());
      }
      idSecurityList = new ArrayList<>(ids);
    }
    final SecuritySearchBuilder builder = new SecuritySearchBuilder(idWatchlist, idCorrelationSet,
        securitycurrencySearch, idTenant, idSecurityList);
    final List<AppliedCriterion> indicatorCriteria = applied.stream().filter(a -> a.resolved().indicator() != null)
        .toList();
    if (indicatorCriteria.isEmpty()) {
      final List<Security> securities = findSecurities(builder, securitycurrencySearch);
      return new AdvancedSearchResult(securities, valuesOf(securities, values), 0);
    }
    return searchWithIndicators(builder, securitycurrencySearch, indicatorCriteria, values, idTenant);
  }

  /** A criterion of a request together with the stored definition of its field. */
  private record AppliedCriterion(AdvancedSearchCriterion criterion, ResolvedField resolved) {
    AdvancedSearchValueType valueType() {
      return resolved.field().getValueType();
    }

    String key() {
      return resolved.field().getKey();
    }
  }

  /**
   * Validates the advanced criteria of a request and resolves them against the fields of the user. An ISIN search
   * ignores them, as it ignores every other criterion, so nothing is read and no indicator is computed for it.
   *
   * @param securitycurrencySearch the request
   * @param user                   the logged-in user whose fields may be used
   * @return the criteria to apply, empty without criteria or with an ISIN
   */
  private List<AppliedCriterion> appliedCriteria(final SecuritycurrencySearch securitycurrencySearch, final User user) {
    final List<AdvancedSearchCriterion> criteria = securitycurrencySearch.getAdvancedCriteria();
    if (criteria.isEmpty()) {
      return List.of();
    }
    final Map<String, ResolvedField> catalogue = advancedSearchFieldService.resolve(user);
    AdvancedSearchMatcher.validate(criteria,
        catalogue.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().field())));
    if (securitycurrencySearch.getIsin() != null) {
      return List.of();
    }
    return criteria.stream().map(c -> new AppliedCriterion(c, catalogue.get(c.getField()))).toList();
  }

  /**
   * Finds the securities that satisfy all criteria on user-defined fields. The stored values of each field are read
   * once and compared in Java, so that text that is not a number or a date never matches.
   *
   * @param udfCriteria the criteria on user-defined fields, not empty
   * @param values      receives the matched value per security id and field key
   * @return the ids of the securities that satisfy every criterion
   */
  private Set<Integer> udfMatches(final List<AppliedCriterion> udfCriteria,
      final Map<Integer, Map<String, Object>> values) {
    Set<Integer> ids = null;
    for (AppliedCriterion applied : udfCriteria) {
      final UDFMetadataSecurity udf = applied.resolved().udf();
      final Set<Integer> matched = new HashSet<>();
      for (Object[] row : udf.getShareMode() != grafiosch.types.UDFShareMode.UDF_SHARE_NONE
          ? securityJpaRepository.findSharedUdfValuesOfField(udf.getIdUDFMetadata())
          : securityJpaRepository.findUdfValuesOfField(udf.getIdUser(), udf.getIdUDFMetadata())) {
        final Object value = AdvancedSearchMatcher.parseUdfValue((String) row[1], applied.valueType());
        if (AdvancedSearchMatcher.matches(applied.criterion(), applied.valueType(), value)) {
          final Integer idSecurity = ((Number) row[0]).intValue();
          matched.add(idSecurity);
          values.computeIfAbsent(idSecurity, _ -> new HashMap<>()).put(applied.key(),
              AdvancedSearchMatcher.displayValue(value));
        }
      }
      ids = ids == null ? matched : ids;
      ids.retainAll(matched);
      if (ids.isEmpty()) {
        break;
      }
    }
    return ids;
  }

  /**
   * Evaluates the indicator criteria on the securities that remain after all other criteria. The number of candidates
   * is counted before any entity is loaded; more candidates than the limit abort the search, because a truncated list
   * would look like a complete result.
   */
  private AdvancedSearchResult searchWithIndicators(final SecuritySearchBuilder builder,
      final SecuritycurrencySearch securitycurrencySearch, final List<AppliedCriterion> indicatorCriteria,
      final Map<Integer, Map<String, Object>> values, final Integer idTenant) {
    final int limit = indicatorCriteria.stream().anyMatch(a -> a.resolved().field().isCandidateLimited())
        ? AdvancedSearchField.MAX_INDICATOR_CANDIDATES_SERIES
        : AdvancedSearchField.MAX_INDICATOR_CANDIDATES_LIGHT;
    if (securityJpaRepository.count(builder) > limit) {
      throw new DataViolationException(AdvancedSearchMatcher.VIOLATION_FIELD, "gt.advanced.search.indicator.candidates",
          new Object[] { limit });
    }
    final List<Security> candidates = findSecurities(builder, securitycurrencySearch);
    final List<WatchlistIndicatorColumn> columns = indicatorCriteria.stream().map(a -> a.resolved().indicator())
        .toList();
    final IndicatorBatch batch = watchlistIndicatorReport.evaluate(candidates, columns, idTenant, ClientClock.today());
    final List<Security> matched = new ArrayList<>();
    int notEvaluated = 0;
    for (Security security : candidates) {
      final Map<Integer, IndicatorCell> cells = batch.cells.getOrDefault(security.getIdSecuritycurrency(), Map.of());
      final Map<String, Object> found = new HashMap<>();
      final boolean allEvaluated = matchIndicators(indicatorCriteria, cells, found);
      if (!allEvaluated) {
        notEvaluated++;
      } else if (found.size() == indicatorCriteria.size()) {
        matched.add(security);
        values.computeIfAbsent(security.getIdSecuritycurrency(), _ -> new HashMap<>()).putAll(found);
      }
    }
    return new AdvancedSearchResult(matched, valuesOf(matched, values), notEvaluated);
  }

  /**
   * Applies the indicator criteria to the cells of one security.
   *
   * @param criteria the indicator criteria
   * @param cells    the cells of the security by column id
   * @param found    receives the value of every criterion that is satisfied, by field key
   * @return false if at least one cell could not be evaluated, true if all cells have a value
   */
  private boolean matchIndicators(final List<AppliedCriterion> criteria, final Map<Integer, IndicatorCell> cells,
      final Map<String, Object> found) {
    boolean allEvaluated = true;
    for (AppliedCriterion applied : criteria) {
      final IndicatorCell cell = cells.get(applied.resolved().indicator().getId());
      if (cell == null || cell.status() != IndicatorCellStatus.OK) {
        allEvaluated = false;
      } else if (AdvancedSearchMatcher.matches(applied.criterion(), applied.valueType(), cell.value())) {
        found.put(applied.key(), cell.value());
      }
    }
    return allEvaluated;
  }

  private static Map<Integer, Map<String, Object>> valuesOf(final List<Security> securities,
      final Map<Integer, Map<String, Object>> values) {
    final Map<Integer, Map<String, Object>> result = new HashMap<>();
    for (Security security : securities) {
      final Map<String, Object> found = values.get(security.getIdSecuritycurrency());
      if (found != null) {
        result.put(security.getIdSecuritycurrency(), found);
      }
    }
    return result;
  }

  private List<Security> findSecurities(final SecuritySearchBuilder builder,
      final SecuritycurrencySearch securitycurrencySearch) {
    try {
      return this.securityJpaRepository.findAll(builder);
    } catch (InvalidDataAccessResourceUsageException | JpaSystemException ex) {
      // The pattern compiled in Java but the database refused it. Without a regular expression the same exception
      // means a real defect and must keep its stack trace.
      if (!securitycurrencySearch.isNameRegex()) {
        throw ex;
      }
      throw invalidNameRegex(securitycurrencySearch.getName());
    }
  }

  /**
   * Rejects a name pattern that cannot be used as a regular expression before it reaches the database.
   * <p>
   * The search endpoints take their criteria as plain query parameters and are not bean validated, so the pattern is
   * checked here — the single point through which every security search of {@code SecurityResource},
   * {@code WatchlistJpaRepositoryImpl} and {@code CorrelationSetJpaRepositoryImpl} passes. The length is capped as
   * well, so that a deliberately pathological pattern cannot be sent to the endpoint directly.
   * </p>
   *
   * @param securitycurrencySearch the search criteria, checked only when its name is used as a regular expression
   * @throws DataViolationException if the pattern is too long or is not a valid regular expression
   */
  private void checkNameRegex(final SecuritycurrencySearch securitycurrencySearch) {
    final String name = securitycurrencySearch.getName();
    if (!securitycurrencySearch.isNameRegex() || name == null || name.isBlank()) {
      return;
    }
    if (name.length() > MAX_NAME_REGEX_LENGTH) {
      throw invalidNameRegex(name);
    }
    try {
      Pattern.compile(name);
    } catch (PatternSyntaxException e) {
      throw invalidNameRegex(name);
    }
  }

  private DataViolationException invalidNameRegex(final String name) {
    return new DataViolationException("name", "gt.search.name.regex.invalid", new Object[] { name });
  }

  @Override
  public List<Security> tryUpToIntradayDataWhenRetryIntraLoadGreaterThan0(Integer idTenant, Integer idWatchlist) {
    return intradayThruConnector.updateLastPriceOfSecuritycurrency(securityJpaRepository
        .findWithConnectorByIdTenantAndIdWatchlistWhenRetryIntraGreaterThan0(idTenant, idWatchlist), (short) -1, false);
  }

  @Override
  public List<Security> getTradableSecuritiesByTenantAndIdWatschlist(Integer idWatchlist) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return securityJpaRepository.getTradableSecuritiesByTenantAndIdWatschlist(user.getIdTenant(), idWatchlist);

  }

  @Override
  public List<Security> findByActiveToDateGreaterThanEqualOrderByName(final String dateString) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    final LocalDate untilDate = LocalDate.parse(dateString);
    return securityJpaRepository.findByActiveToDateGreaterThanEqualAndIdTenantPrivateIsNullOrIdTenantPrivateOrderByName(
        untilDate, user.getIdTenant());
  }

  @Override
  public SplitAdjustedHistoryquotesResult isLatestSplitHistoryquotePossibleAdjusted(Security security,
      List<Securitysplit> securitysplits) throws Exception {

    SplitAdjustedHistoryquotesResult sahr = new SplitAdjustedHistoryquotesResult(
        SplitAdjustedHistoryquotes.NOT_DETCTABLE, null);
    Optional<Securitysplit> maxSecuritysplitOpt = securitysplits.stream()
        .max(Comparator.comparing(Securitysplit::getSplitDate));
    if (!maxSecuritysplitOpt.isEmpty()) {
      Securitysplit youngestSplit = maxSecuritysplitOpt.get();

      LocalDate fromDate = youngestSplit.getSplitDate().plusDays(GlobalConstants.SPLIT_DAYS_LOCK_BACK_START_DATE * -1);
      LocalDate toDate = youngestSplit.getSplitDate()
          .plusDays(GlobalConstants.SPLIT_DAYS_LOOK_BACK_END_DATE_BEFORE_SPLIT * -1);

      List<Historyquote> hqConnectorList = getDataByConnnector(security, fromDate, toDate);
      List<Historyquote> hqPersistentList = historyquoteJpaRepository
          .findByIdSecuritycurrencyAndDateBetweenOrderByDate(security.getIdSecuritycurrency(), fromDate, toDate);

      Map<LocalDate, Historyquote> hqPersistentMap = hqPersistentList.stream()
          .collect(Collectors.toMap(Historyquote::getDate, Function.identity()));

      int differentCloseCount = 0;
      int theSameCloseCount = 0;
      for (Historyquote hqConnector : hqConnectorList) {
        Historyquote hqPersistent = hqPersistentMap.get(hqConnector.getDate());
        if (hqPersistent != null) {
          if (hqPersistent.getClose() != hqConnector.getClose()) {
            differentCloseCount++;
          } else {
            theSameCloseCount++;
          }
        }
      }
      sahr.sah = (differentCloseCount > 0 && theSameCloseCount == 0) ? SplitAdjustedHistoryquotes.ADJUSTED_NOT_LOADED
          : SplitAdjustedHistoryquotes.NOT_DETCTABLE;
      if (sahr.sah == SplitAdjustedHistoryquotes.NOT_DETCTABLE
          && isStoredHistoryAdjusted(security, youngestSplit, fromDate)) {
        sahr.sah = SplitAdjustedHistoryquotes.ADJUSTED_WITH_CONNECTOR;
      } else if (sahr.sah == SplitAdjustedHistoryquotes.NOT_DETCTABLE) {
        sahr.addDaysForNextAttempt = getNextAttemptInDaysForSplitHistorical(security, youngestSplit.getSplitDate());
      }
    }
    return sahr;
  }

  /**
   * Whether the stored history already reflects the split. Equal closes of provider and database alone do not tell it:
   * they are equal both when the provider has not adjusted yet and when the adjusted history was loaded before.
   *
   * @param security the security the quotes belong to
   * @param split    the youngest split
   * @param fromDate the first day compared with the provider
   * @return true when the stored closes show no jump of the split
   */
  private boolean isStoredHistoryAdjusted(Security security, Securitysplit split, LocalDate fromDate) {
    return split.isReflectedBy(
        historyquoteJpaRepository.findByIdSecuritycurrencyAndDateBetweenOrderByDate(security.getIdSecuritycurrency(),
            fromDate, split.getSplitDate().plusDays(GlobalConstants.SPLIT_DAYS_LOOK_AHEAD_FOR_JUMP)));
  }

  private Integer getNextAttemptInDaysForSplitHistorical(Security security, LocalDate splitDate) throws Exception {
    IFeedConnector feedConnector = ConnectorHelper.getConnectorByConnectorId(feedConnectorbeans,
        security.getIdConnectorHistory(), IFeedConnector.FeedSupport.FS_HISTORY);
    return feedConnector.getNextAttemptInDaysForSplitHistorical(splitDate);
  }

  private List<Historyquote> getDataByConnnector(Security security, LocalDate fromDate, LocalDate toDate)
      throws Exception {
    IFeedConnector feedConnector = ConnectorHelper.getConnectorByConnectorId(feedConnectorbeans,
        security.getIdConnectorHistory(), IFeedConnector.FeedSupport.FS_HISTORY);
    return getHistoryQuote(security, fromDate, toDate, feedConnector);
  }

  @Override
  protected Security beforeSave(Security security, Security existingSecurity, User user) throws Exception {
    Security cloneSecurity = null;
    if (security.getIdTenantPrivate() != null && !user.getIdTenant().equals(security.getIdTenantPrivate())) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    if (security.getIdInstrumentLogo() != null
        && !instrumentLogoJpaRepository.existsById(security.getIdInstrumentLogo())) {
      throw new DataViolationException("id.instrument.logo", "gt.logo.not.found", null);
    }
    checkAssetclassAndSpezInstrumentForExisting(security, existingSecurity);
    checkStockexchangeCategoryForExisting(security, existingSecurity);
    security.clearProperties();
    ThruCalculationHelper.checkFormulaAgainstInstrumetLinks(security, user.getLocaleStr());
    if (existingSecurity != null && existingSecurity.isDerivedInstrument()) {
      setSecurityDerivedLinks(security, existingSecurity);
    }
    if (existingSecurity != null) {
      try {
        cloneSecurity = new Security();
        BeanUtils.copyProperties(cloneSecurity, existingSecurity);
      } catch (IllegalAccessException | InvocationTargetException e) {
        log.error(e.getMessage(), e);
      }
    }

    return cloneSecurity;
  }

  /**
   * Rejects a move of an instrument to a stock exchange of the other kind once prices were recorded for it or it was
   * traded. The {@code noMarketValue} flag of the exchange decides where those prices live: an instrument on an
   * ordinary exchange owns history quotes, one on an exchange without market value owns the periods entered by the
   * user. Crossing that boundary would leave the instrument with rows in one table while the application reads the
   * other, and it may end up carrying both kinds at once; a traded instrument would additionally lose the valuation of
   * its positions. As long as nothing is recorded and nothing is traded there is nothing to invalidate, so a wrongly
   * chosen exchange stays correctable.
   *
   * <p>
   * The target exchange is read from the database instead of being taken from the submitted instrument, because a newly
   * picked exchange arrives as its ID alone and its flag would not be filled.
   * </p>
   *
   * @param security         the instrument as it was submitted
   * @param existingSecurity the persisted instrument, {@code null} while it is being created
   */
  private void checkStockexchangeCategoryForExisting(Security security, Security existingSecurity) {
    if (existingSecurity == null || security.getStockexchange() == null
        || security.getStockexchange().getIdStockexchange() == null) {
      return;
    }
    Stockexchange target = stockexchangeJpaRepository.findById(security.getStockexchange().getIdStockexchange())
        .orElseThrow(() -> new IllegalArgumentException("The stock exchange does not exists!"));
    if (existingSecurity.getStockexchange().isNoMarketValue() != target.isNoMarketValue()
        && isStockexchangeCategoryLocked(existingSecurity.getIdSecuritycurrency())) {
      throw new DataViolationException("STOCKEXCHANGE", "gt.security.stockexchange.category.locked", null);
    }
  }

  @Override
  public boolean isStockexchangeCategoryLocked(Integer idSecuritycurrency) {
    return hasPriceData(idSecuritycurrency) || securityJpaRepository.hasSecurityTransaction(idSecuritycurrency);
  }

  /**
   * Tells whether prices were already recorded for the instrument. The system created period every instrument on a
   * stock exchange without market value carries is left out, it says nothing about what the user recorded.
   *
   * @param idSecuritycurrency the security to check
   * @return true when a history quote or a period entered by the user exists
   */
  private boolean hasPriceData(Integer idSecuritycurrency) {
    return historyquoteJpaRepository.existsByIdSecuritycurrency(idSecuritycurrency)
        || historyquotePeriodJpaRepository.existsByIdSecuritycurrencyAndCreateType(idSecuritycurrency,
            HistoryquotePeriodCreateType.USER_CREATED.getValue());
  }

  private void checkAssetclassAndSpezInstrumentForExisting(Security security, Security existingSecurity) {
    if (existingSecurity != null && !security.isDerivedInstrument()) {
      if ((existingSecurity.getAssetClass().getSpecialInvestmentInstrument() != security.getAssetClass()
          .getSpecialInvestmentInstrument()
          || existingSecurity.getAssetClass().getCategoryType() != security.getAssetClass().getCategoryType())
          && securityJpaRepository.hasSecurityTransaction(existingSecurity.getIdSecuritycurrency())) {
        throw new IllegalArgumentException("Property financial instrument and asset class can no longer be changed!");
      }
    }
  }

  @Override
  public void checkAndClearSecuritycurrencyConnectors(final Security security) {
    checkAndClearConnectors(security, null);
  }

  @Override
  protected boolean isListingChanged(Security changed, Security existing) {
    // Nothing is loaded for an ended security, so a defective address must not prevent its end
    boolean activated = !Objects.equals(changed.getActiveToDate(), existing.getActiveToDate())
        && !changed.getActiveToDate().isBefore(ClientClock.today());
    return !(Objects.equals(changed.getIsin(), existing.getIsin())
        && Objects.equals(changed.getTickerSymbol(), existing.getTickerSymbol())
        && Objects.equals(changed.getCurrency(), existing.getCurrency()) && !activated
        && !isStockexchangeChanged(changed, existing)
        && Objects.equals(changed.getAssetClass().getIdAssetClass(), existing.getAssetClass().getIdAssetClass()));
  }

  @Override
  protected void afterSave(Security security, Security securityBefore, User user, boolean historyAccessHasChanged) {
    deleteObsoleteHistoryquotePeriods(security, securityBefore);
    deleteFundamentalsWhenIdentityChanged(security, securityBefore);
    if (featureConfig.isSector()) {
      sectorConfigService.afterSave(security, securityBefore);
    }
    if (securityBefore != null && !(Objects.equals(security.getIsin(), securityBefore.getIsin())
        && Objects.equals(security.getIdTenantPrivate(), securityBefore.getIdTenantPrivate()))) {
      securityActionHintService.refresh(List.of(security.getIdSecuritycurrency()));
    }
    if (historyAccessHasChanged) {
      archivePreviousHistoryIfConnectorChanged(security, securityBefore);
      taskDataChangeJpaRepository.save(new TaskDataChange(TaskTypeExtended.SECURITY_LOAD_HISTORICAL_INTRA_PRICE_DATA,
          TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), security.getIdSecuritycurrency(),
          Security.class.getSimpleName()));
    }

    if ((securityBefore != null
        && !(Objects.equals(security.getIdConnectorSplit(), securityBefore.getIdConnectorSplit())
            && Objects.equals(security.getUrlSplitExtend(), securityBefore.getUrlSplitExtend())))
        || (securityBefore == null && security.getIdConnectorSplit() != null)) {
      // Split connector has changed
      taskDataChangeJpaRepository.save(
          new TaskDataChange(TaskTypeExtended.SECURITY_SPLIT_UPDATE_FOR_SECURITY, TaskDataExecPriority.PRIO_NORMAL,
              LocalDateTime.now().plusMinutes(5), security.getIdSecuritycurrency(), Security.class.getSimpleName()));
    }

    if (security.getIdConnectorDividend() == null) {
      if ((securityBefore == null || securityBefore.getIdConnectorDividend() != null)
          && DividendSplitsHelper.needsPeerWithoutConnector(security)
          && globalparametersJpaRepository.isGNetOperational()) {
        // After the splits, with which the dividends of a peer must agree
        DividendSplitsHelper.queuePeerDividends(security, LocalDateTime.now().plusMinutes(10),
            taskDataChangeJpaRepository);
      }
    } else if (securityBefore == null
        || !(Objects.equals(security.getIdConnectorDividend(), securityBefore.getIdConnectorDividend())
            && Objects.equals(security.getUrlDividendExtend(), securityBefore.getUrlDividendExtend()))) {
      // Dividend connector has changed
      taskDataChangeJpaRepository.save(
          new TaskDataChange(TaskTypeExtended.SECURITY_DIVIDEND_UPDATE_FOR_SECURITY, TaskDataExecPriority.PRIO_NORMAL,
              LocalDateTime.now().plusMinutes(5), security.getIdSecuritycurrency(), Security.class.getSimpleName()));
    }
  }

  /**
   * Removes the periods an instrument carried while it belonged to a stock exchange without market value, after it was
   * moved to an exchange which delivers quotes. Every such instrument owns at least the period
   * {@code adjustHistoryquotePeriod} creates for it, and that period would otherwise stay behind invisibly: the tab
   * offering it disappears with the move, while {@code Historyquote.getIdDateCloseByIdsAndDate} keeps reading it and
   * would return it a second time next to the quote of the same day.
   *
   * <p>
   * A period entered by the user cannot be reached here, because {@link #checkStockexchangeCategoryForExisting} rejects
   * the move as soon as one exists. The target exchange is read from the database for the reason given there: a newly
   * picked exchange arrives as its ID alone.
   * </p>
   *
   * @param security       the saved instrument
   * @param securityBefore the instrument as it was persisted before this save, {@code null} on creation
   */
  private void deleteObsoleteHistoryquotePeriods(Security security, Security securityBefore) {
    if (securityBefore == null || securityBefore.getStockexchange() == null
        || !securityBefore.getStockexchange().isNoMarketValue() || security.getStockexchange() == null
        || security.getStockexchange().getIdStockexchange() == null) {
      return;
    }
    Stockexchange target = stockexchangeJpaRepository.findById(security.getStockexchange().getIdStockexchange())
        .orElseThrow(() -> new IllegalArgumentException("The stock exchange does not exists!"));
    if (!target.isNoMarketValue()) {
      historyquotePeriodJpaRepository.deleteByIdSecuritycurrency(security.getIdSecuritycurrency());
    }
  }

  /**
   * Deletes the stored fundamental values of a security when a change makes them describe something else: another
   * currency, another ISIN (Eulerpool asks by ISIN), or another symbol of the Yahoo or Finnhub intraday connector, from
   * which those sources derive their symbol. The next weekly run loads them again. A change of the Yahoo symbol of the
   * user-defined field is handled where that field is written.
   *
   * @param security       the saved security
   * @param securityBefore the security as it was persisted before this save, {@code null} on creation
   */
  private void deleteFundamentalsWhenIdentityChanged(Security security, Security securityBefore) {
    if (securityBefore == null) {
      return;
    }
    boolean fundamentalSymbolChanged = (isFundamentalSymbolConnector(security.getIdConnectorIntra())
        || isFundamentalSymbolConnector(securityBefore.getIdConnectorIntra()))
        && !(Objects.equals(security.getIdConnectorIntra(), securityBefore.getIdConnectorIntra())
            && Objects.equals(security.getUrlIntraExtend(), securityBefore.getUrlIntraExtend()));
    if (fundamentalSymbolChanged || !Objects.equals(security.getCurrency(), securityBefore.getCurrency())
        || !Objects.equals(security.getIsin(), securityBefore.getIsin())) {
      securityFundamentalJpaRepository.deleteByIdSecuritycurrency(security.getIdSecuritycurrency());
    }
  }

  private static boolean isFundamentalSymbolConnector(String idConnector) {
    return (BaseFeedConnector.ID_PREFIX + YahooHelper.YAHOO).equals(idConnector)
        || (BaseFeedConnector.ID_PREFIX + "finnhub").equals(idConnector);
  }

  private void setSecurityDerivedLinks(Security security, Security existingSecurity) {
    List<SecurityDerivedLink> securityDerivedLinks = securityDerivedLinkJpaRepository
        .findByIdEmIdSecuritycurrencyOrderByIdEmIdSecuritycurrency(existingSecurity.getIdSecuritycurrency());
    existingSecurity
        .setSecurityDerivedLinks(securityDerivedLinks.toArray(new SecurityDerivedLink[securityDerivedLinks.size()]));
    for (int i = 0; i < security.getSecurityDerivedLinks().length; i++) {
      security.getSecurityDerivedLinks()[i].setIdSecuritycurrency(security.getIdSecuritycurrency());
    }
  }

  @Override
  public boolean checkUserCanChangeDerivedFields(User user, Security security, Security existingSecurity) {
    boolean hasRights = UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, existingSecurity);
    if (!hasRights && existingSecurity != null && existingSecurity.isDerivedInstrument()) {
      setSecurityDerivedLinks(security, existingSecurity);
      if (!UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, existingSecurity)
          && hasDerivedFieldsChanged(security, existingSecurity)) {
        throw new SecurityException(BaseConstants.FILED_EDIT_SECURITY_BREACH);
      }
    }
    return hasRights;
  }

  @Override
  protected Security afterMainEntitySaved(Security security, Security beforSaveSecuritycurrency) {
    if (security.isDerivedInstrument()) {
      securityDerivedLinkJpaRepository.deleteByIdEmIdSecuritycurrency(security.getIdSecuritycurrency());
      List<SecurityDerivedLink> securityDerivedLinks = Arrays
          .asList(beforSaveSecuritycurrency.getSecurityDerivedLinks());
      securityDerivedLinks
          .forEach(securityDerivedLink -> securityDerivedLink.setIdSecuritycurrency(security.getIdSecuritycurrency()));
      securityDerivedLinkJpaRepository.saveAll(Arrays.asList(beforSaveSecuritycurrency.getSecurityDerivedLinks()));
    } else if (security.getStockexchange().isNoMarketValue()) {
      historyquotePeriodJpaRepository.adjustHistoryquotePeriod(security);
    }
    return security;
  }

  @Override
  public InstrumentStatisticsResult getSecurityStatisticsReturnResult(Integer idSecuritycurrency, LocalDate dateFrom,
      LocalDate dateTo) throws IllegalAccessException, InvocationTargetException, NoSuchMethodException {
    var securityStatisticsSummary = new InstrumentStatisticsSummary(securityJpaRepository, tenantJpaRepository,
        currencypairJpaRepository, riskFreeRateService);
    securityStatisticsSummary.prepareSecurityCurrencypairs(idSecuritycurrency);
    AnnualisedPerformance ap = securityStatisticsSummary.getAnnualisedSecurityPerformance();
    StatisticsSummary stats = securityStatisticsSummary.getStandardDeviation(jdbcTemplate, dividendJpaRepository,
        dateFrom, dateTo, false);
    securityStatisticsSummary.populateSharpeRatios(ap, stats, dateTo != null ? dateTo : LocalDate.now());
    return new InstrumentStatisticsResult(ap, stats);
  }

  @Override
  public SeasonalReturnsResult getSeasonalReturns(Integer idSecuritycurrency, SeasonalPeriodType periodType,
      boolean includeDividends, boolean inTenantCurrency) {
    return new SeasonalReturnsReport(securityJpaRepository, tenantJpaRepository, currencypairJpaRepository,
        riskFreeRateService).calculate(idSecuritycurrency, periodType, includeDividends, inTenantCurrency);
  }

  @Override
  public List<Historyquote> fillGap(Security security) {
    List<Historyquote> historyquotesFill = new ArrayList<>();
    // Without at least one real quote there is no anchor to fill from; never fabricate from nothing.
    if (security.getHistoryquoteList().isEmpty()) {
      return historyquotesFill;
    }
    List<LocalDate> missingDates = historyquoteJpaRepository.getMissingEODForSecurityByUpdCalendarIndex(
        security.getStockexchange().getIdIndexUpdCalendar(), security.getIdSecuritycurrency());
    if (!missingDates.isEmpty()) {
      int missingDateCounter = 0;
      int historyIdxFirst = Collections.binarySearch(security.getHistoryquoteList(),
          new Historyquote(missingDates.get(0)), (h1, h2) -> h1.getDate().compareTo(h2.getDate())) * -1 - 1;
      if (historyIdxFirst > 0) {
        fillGapEODAfterFirstHistoryquote(security, historyquotesFill, historyIdxFirst, missingDates,
            missingDateCounter);
      } else {
        skipGapEODBeforeFirstHistoryquote(security, historyquotesFill, missingDates, missingDateCounter);
      }
    }
    return historyquotesFill;
  }

  /**
   * Skips missing trading days that fall <i>before</i> the security's first connector-delivered quote, then delegates
   * the remaining (interior) gaps to {@link #fillGapEODAfterFirstHistoryquote}.
   *
   * <p>
   * The span between the trade date ({@code activeFromDate}, often defaulted to
   * {@link grafioschtrader.GlobalConstants#OLDEST_TRADING_DAY}) and the first quote the connector actually returns must
   * never be fabricated with a carried-back close — the instrument did not trade then. Pre-first-quote history can only
   * legitimately come from {@code historyquote_legacy} (real preserved data) via {@code supplementFromShadow}; that
   * archive intentionally ignores synthetic {@link HistoryquoteCreateType#FILL_GAP_BY_CONNECTOR} rows. Therefore these
   * leading missing dates are skipped rather than filled.
   *
   * @param security           The security for which to fill history quote gaps.
   * @param historyquotesFill  A list to which interior gap {@link Historyquote} objects will be added.
   * @param missingDates       A sorted list of dates for which EOD data is missing.
   * @param missingDateCounter The starting index in {@code missingDates} to process.
   */
  private void skipGapEODBeforeFirstHistoryquote(Security security, List<Historyquote> historyquotesFill,
      List<LocalDate> missingDates, int missingDateCounter) {
    LocalDate firstRealDate = security.getHistoryquoteList().get(0).getDate();
    while (missingDateCounter < missingDates.size() && firstRealDate.isAfter(missingDates.get(missingDateCounter))) {
      missingDateCounter++;
    }
    fillGapEODAfterFirstHistoryquote(security, historyquotesFill, 0, missingDates, missingDateCounter);
  }

  /**
   * Fills gaps in End-Of-Day (EOD) history quotes for a security after its first recorded history quote or within
   * existing recorded history quotes. This method iterates through missing dates and uses the closing price of the last
   * known history quote to fill the subsequent missing dates until the next available recorded quote is encountered or
   * all missing dates are filled.
   *
   * @param security           The security for which to fill history quote gaps.
   * @param historyquotesFill  A list to which the newly created {@link Historyquote} objects will be added.
   * @param historyIdx         The starting index in the security's existing {@code historyquoteList} to consider.
   * @param missingDates       A sorted list of dates for which EOD data is missing.
   * @param missingDateCounter The starting index in {@code missingDates} to process.
   */
  private void fillGapEODAfterFirstHistoryquote(Security security, List<Historyquote> historyquotesFill, int historyIdx,
      List<LocalDate> missingDates, int missingDateCounter) {
    List<Historyquote> hql = security.getHistoryquoteList();
    while (missingDateCounter < missingDates.size()) {
      if (historyIdx == hql.size()
          || historyIdx < hql.size() && missingDates.get(missingDateCounter).isBefore(hql.get(historyIdx).getDate())) {
        historyquotesFill
            .add(new Historyquote(security.getIdSecuritycurrency(), HistoryquoteCreateType.FILL_GAP_BY_CONNECTOR,
                missingDates.get(missingDateCounter), hql.get(historyIdx - 1).getClose()));
        missingDateCounter++;
      } else {
        historyIdx = Collections.binarySearch(hql, new Historyquote(missingDates.get(missingDateCounter)),
            (h1, h2) -> h1.getDate().compareTo(h2.getDate())) * -1 - 1;
      }
    }
  }

  @Override
  public HistoryquoteJpaRepository getHistoryquoteJpaRepository() {
    return historyquoteJpaRepository;
  }

  @Override
  @Transactional
  public Map<Integer, String> getSecurityCurrencyPairInfo() {
    return securityJpaRepository.getAllTaskDataChangeSecurityCurrencyPairInfoWithId()
        .collect(Collectors.toMap(isi -> isi.getIdSecuritycurrency(), isi -> isi.getTooltip()));
  }

  @Override
  @Transactional
  public void resetRetryCountersByConnector(String connectorId, LocalDate activeOnDate) {
    securityJpaRepository.resetRetryHistoryByConnector(activeOnDate, connectorId);
    securityJpaRepository.resetRetryIntraByConnector(activeOnDate, connectorId);
  }

  @Override
  @SuppressWarnings("unchecked")
  public List<Security> findByIsinCurrencyTuples(List<String[]> isinCurrencyPairs) {
    if (isinCurrencyPairs == null || isinCurrencyPairs.isEmpty()) {
      return Collections.emptyList();
    }

    // Build dynamic SQL with tuple IN clause: WHERE (isin, currency) IN (('US123','USD'), ('DE456','EUR'), ...)
    StringBuilder sql = new StringBuilder();
    sql.append("SELECT * FROM security s ");
    sql.append("JOIN securitycurrency sc ON s.id_securitycurrency = sc.id_securitycurrency ");
    sql.append("WHERE (s.isin, s.currency) IN (");

    List<Object> params = new ArrayList<>();
    for (int i = 0; i < isinCurrencyPairs.size(); i++) {
      if (i > 0) {
        sql.append(", ");
      }
      sql.append("(?, ?)");
      params.add(isinCurrencyPairs.get(i)[0]); // isin
      params.add(isinCurrencyPairs.get(i)[1]); // currency
    }
    sql.append(")");

    var query = entityManager.createNativeQuery(sql.toString(), Security.class);
    for (int i = 0; i < params.size(); i++) {
      query.setParameter(i + 1, params.get(i));
    }

    return query.getResultList();
  }

  @Override
  @Transactional
  @Modifying
  public List<Security> batchUpdateGTNetExchange(List<Security> securities) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    final List<Security> updatedSecurities = new ArrayList<>();
    final List<GenericConnectorDef> notAllowed = genericConnectorDefJpaRepository.findByGtNetSendAllowedFalse();
    final LocalDateTime now = LocalDateTime.now();
    for (Security security : securities) {
      Security existing = securityJpaRepository.findById(security.getIdSecuritycurrency()).orElse(null);
      if (existing == null) {
        continue;
      }
      if (!UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, existing)) {
        throw new SecurityException(BaseConstants.LIMIT_SECURITY_BREACH);
      }
      if (existing.getIdTenantPrivate() != null) {
        throw new DataViolationException("name", "gt.gtnet.exchange.private.security",
            new Object[] { existing.getName() });
      }
      existing.setGtNetLastpriceRecv(security.isGtNetLastpriceRecv());
      existing.setGtNetHistoricalRecv(security.isGtNetHistoricalRecv());
      existing.setGtNetLastpriceSend(security.isGtNetLastpriceSend());
      existing.setGtNetHistoricalSend(security.isGtNetHistoricalSend());
      checkGtNetSendAllowed(existing, notAllowed);
      existing.setGtNetLastModifiedTime(now);
      updatedSecurities.add(securityJpaRepository.save(existing));
    }
    return updatedSecurities;
  }

}
