/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package grafioschtrader.repository;

import java.lang.annotation.Annotation;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.apache.commons.lang3.SerializationUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.context.SecurityContextHolder;

import grafiosch.common.DataHelper;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertySelectiveUpdatableOrWhenNull;
import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.BaseRepositoryImpl;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafioschtrader.connector.ConnectorHelper;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
import grafioschtrader.defect.DefectField;
import grafioschtrader.defect.SecuritycurrencyDefectService;
import grafioschtrader.dto.ISecuritycurrencyIdDateCloseCreateType;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.priceupdate.historyquote.IHistoryquoteEntityAccess;
import grafioschtrader.priceupdate.historyquote.IHistoryquoteLoad;
import grafioschtrader.priceupdate.intraday.IIntradayEntityAccess;
import grafioschtrader.priceupdate.intraday.IIntradayLoad;
import grafioschtrader.reportviews.SecuritycurrencyPositionSummary;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.reportviews.securitycurrency.ISecurityDataProviderUrls;
import grafioschtrader.reportviews.securitycurrency.SecuritycurrencyPosition;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.LastpriceOrigin;
import grafioschtrader.types.SpecialInvestmentInstruments;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.transaction.Transactional;

public abstract class SecuritycurrencyService<S extends Securitycurrency<S>, U extends SecuritycurrencyPositionSummary<S>>
    extends BaseRepositoryImpl<S>
    implements IHistoryquoteEntityAccess<S>, IIntradayEntityAccess<S>, ISecuritycurrencyService<S> {

  private final Logger log = LoggerFactory.getLogger(this.getClass());

  @Autowired
  protected SecurityServiceAsyncExectuion<S, U> securityServiceAsyncExectuion;

  @Autowired
  protected GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  protected GlobalparametersService globalparametersService;

  @Autowired
  protected GenericConnectorDefJpaRepository genericConnectorDefJpaRepository;

  @Autowired
  protected StockexchangeJpaRepository stockexchangeJpaRepository;

  @Autowired
  protected HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  protected SecuritycurrencyDefectService securitycurrencyDefectService;

  @PersistenceContext
  protected EntityManager entityManager;

  protected IHistoryquoteLoad<S> historyquoteThruConnector;

  protected IIntradayLoad<S> intradayThruConnector;

  /**
   * Programmed connectors injected by Spring plus the generic connectors that {@code GenericFeedConnectorFactory} adds
   * and removes at runtime. A copy-on-write list, because price loading and the lookups read it while a reload of the
   * generic connectors changes it. {@code HistoryquoteThruConnector} and {@code IntradayThruConnector} hold the same
   * reference.
   */
  protected List<IFeedConnector> feedConnectorbeans = new CopyOnWriteArrayList<>();

  @Autowired(required = false)
  void setFeedConnectorbeans(List<IFeedConnector> feedConnectors) {
    this.feedConnectorbeans = new CopyOnWriteArrayList<>(feedConnectors);
  }

  // public abstract JpaRepository<S, Integer> getJpaRepository();

  /**
   * Checks if the data provider was changed by the user and the EOD must be reloaded.
   *
   * @param securityCurrencyChanged
   * @param securitycurreny2
   * @return
   */
  protected abstract boolean historyNeedToBeReloaded(S securityCurrencyChanged, S securitycurreny2);

  protected abstract IHistoryquoteLoad<S> getHistorquoteLoad(S securitycurrency);

  private boolean asyncHistoryquotes;

  @Value("${gt.security.async.historyquotes}")
  public void setApiKey(boolean asyncHistoryquotes) {
    this.asyncHistoryquotes = asyncHistoryquotes;
  }

  protected S createWithHistoryQuote(final S securitycurrency) throws Exception {
    return getHistorquoteLoad(securitycurrency).createHistoryQuotesAndSave(this, securitycurrency, null, null);
  }

  protected void reloadAsyncHistoryquotes(S createEditSecuritycurrency) {
    getHistorquoteLoad(createEditSecuritycurrency).reloadAsyncFullHistoryquote(securityServiceAsyncExectuion, this,
        createEditSecuritycurrency);
  }

  protected S afterFullLoad(final S securitycurrency) throws Exception {
    return securitycurrency;
  }

  /**
   * Called before the stored history of an instrument is deleted for a full reload, in the transaction of the reload.
   * Default implementation is a no-op; {@link SecurityJpaRepositoryImpl} decides the history basis of the spin-offs of
   * a parent here, because that decision compares the stored with the delivered series.
   *
   * @param securitycurrency the instrument whose history is reloaded in full
   */
  protected void beforeFullHistoryReload(S securitycurrency) {
    // no-op; overridden in SecurityJpaRepositoryImpl
  }

  @Override
  public List<Historyquote> acceptPeerHistoryquotes(S securitycurrency, List<Historyquote> historyquotes) {
    return historyquotes;
  }

  /**
   * Supplements the live historyquote table with archived rows from historyquote_legacy that the current connector does
   * not cover. Default implementation is a no-op — only {@link SecurityJpaRepositoryImpl} produces shadow rows;
   * currency-pair flows never do. Called from {@link SecurityServiceAsyncExectuion#asyncLoadHistoryIntraData} after a
   * wipe-and-reload so the shadow is re-merged on the async path the same way the sync
   * {@code rebuildSecurityCurrencypairHisotry} does.
   */
  protected void supplementFromShadow(Integer idSecuritycurrency) {
    // no-op; overridden in SecurityJpaRepositoryImpl
  }

  @Override
  public void setSecuritycurrencyHistoricalDownloadLink(final SecuritycurrencyPosition<S> securitycurrencyPosition) {
    setSecuritycurrencyHistoricalDownloadLink(securitycurrencyPosition.securitycurrency, securitycurrencyPosition);
  }

  @Override
  public void setSecuritycurrencyHistoricalDownloadLink(S securitycurrency, ISecurityDataProviderUrls urlHolder) {
    urlHolder.setHistoricalUrl(
        getHistorquoteLoad(securitycurrency).getSecuritycurrencyHistoricalDownloadLinkAsUrlStr(securitycurrency));
  }

  protected S updateLastPriceSecurityCurrency(final S securitycurrency, final short maxIntraRetry,
      final int scIntradayUpdateTimeout) {
    return intradayThruConnector.updateLastPriceSecurityCurrency(securitycurrency, maxIntraRetry,
        scIntradayUpdateTimeout);
  }

  @Override
  public void setSecuritycurrencyIntradayDownloadLink(final SecuritycurrencyPosition<S> securitycurrencyPosition) {
    setSecuritycurrencyIntradayDownloadLink(securitycurrencyPosition.securitycurrency, securitycurrencyPosition);
  }

  @Override
  public void setSecuritycurrencyIntradayDownloadLink(S securitycurrency, ISecurityDataProviderUrls urlHolder) {
    urlHolder.setIntradayUrl(intradayThruConnector.getSecuritycurrencyIntraDownloadLinkAsUrlStr(securitycurrency));
  }

  ////////////////////////////////////////////////////////////////
  // Gain and loose calculation
  ////////////////////////////////////////////////////////////////
  public void calcGainLossBasedOnDateOrNewestPrice(final U securitycurrencyPositionSummary,
      final IPositionCloseOnLatestPrice<S, U> positionCloseOnLatestPrice, final LocalDate untilDate) {
    final List<U> securitycurrencyPositionSummaryList = new ArrayList<>();
    securitycurrencyPositionSummaryList.add(securitycurrencyPositionSummary);
    calcGainLossBasedOnDateOrNewestPrice(securitycurrencyPositionSummaryList, positionCloseOnLatestPrice, untilDate);
  }

  public void calcGainLossBasedOnDateOrNewestPrice(final List<U> securitycurrencyPositionSummaryList,
      final IPositionCloseOnLatestPrice<S, U> positionCloseOnLatestPrice, final LocalDate untilDate) {
    final List<Integer> idSecurityList = securitycurrencyPositionSummaryList.stream()
        .map(openSecurityPosition -> openSecurityPosition.securitycurrency.getIdSecuritycurrency())
        .collect(Collectors.toList());

    if (!idSecurityList.isEmpty()) {
      final List<ISecuritycurrencyIdDateCloseCreateType> queryResult = historyquoteJpaRepository
          .getIdDateCloseByIdsAndDate(idSecurityList, untilDate);
      final Map<Integer, ISecuritycurrencyIdDateCloseCreateType> historyquotes = queryResult.stream().collect(
          Collectors.toMap(ISecuritycurrencyIdDateCloseCreateType::getIdSecuritycurrency, Function.identity()));
      for (final U securityPositionSummary : securitycurrencyPositionSummaryList) {
        final ISecuritycurrencyIdDateCloseCreateType historyquote = historyquotes
            .get(securityPositionSummary.securitycurrency.getIdSecuritycurrency());

        Double price = securityPositionSummary.securitycurrency.getSLast();
        LocalDate date = securityPositionSummary.securitycurrency.getSTimestamp() != null
            ? securityPositionSummary.securitycurrency.getSTimestamp().toLocalDate()
            : null;
        if (historyquote != null && (price == null || date == null
            || (date != null && (historyquote.getDate().isAfter(date) || untilDate.isBefore(date))))) {
          price = historyquote.getClose();
          date = historyquote.getDate();
          // The intraday price of this instrument is gone or too young for the reporting date, so what is shown is a
          // closing price. Whether that price was traded or was produced by filling gaps has to reach the user.
          securityPositionSummary.closePriceOrigin = LastpriceOrigin
              .ofHistoryquoteCreateType(historyquote.getCreateType());
        }
        if (date == null || (untilDate != null && date.isAfter(untilDate))) {
          price = null;
          date = null;
        }
        if (price == null) {
          // The substitute keeps the downstream calculation from failing, but it is not a price. Marking it as such is
          // what allows a report to leave the position out of its totals instead of valuing it at zero or at one.
          price = (securityPositionSummary.closePrice != null) ? securityPositionSummary.closePrice : 0.0;
          securityPositionSummary.priceMissing = true;
          log.warn("No price for instrument {} on {}", securityPositionSummary.securitycurrency.getIdSecuritycurrency(),
              untilDate);
        }
        price = (securityPositionSummary instanceof SecurityPositionSummary)
            ? price * ((SecurityPositionSummary) securityPositionSummary).closePriceFactor
            : price;
        positionCloseOnLatestPrice.calculatePositionClose(securityPositionSummary, price);
        securityPositionSummary.closePrice = price;
        securityPositionSummary.closeDate = date;
      }
    }
  }

  @Override
  public List<IFeedConnector> getFeedConnectors() {
    return feedConnectorbeans;
  }

  @Override
  public List<IFeedConnector> getFeedConnectors(final boolean isCurrency) {
    return feedConnectorbeans.stream()
        .filter(
            (fc -> fc.isActivated() && (isCurrency && fc.supportsCurrency() || !isCurrency && fc.supportsSecurity())))
        .sorted(Comparator.comparing(IFeedConnector::getReadableName, String::compareToIgnoreCase))
        .collect(Collectors.toList());
  }

  @Override
  public List<IFeedConnector> getFeedConnectors(final boolean isCurrency, Integer idStockexchange,
      AssetclassType assetclassType, SpecialInvestmentInstruments specInvInstrument) {
    List<IFeedConnector> base = getFeedConnectors(isCurrency);
    // Context-aware filter is only applied in mode 2 and only when the caller actually supplied enough context.
    // Mode 0/1 and the legacy no-context call path keep the unfiltered behaviour so non-UI callers are unaffected.
    if (globalparametersService.getForceConnectorMatch() != 2 || assetclassType == null || specInvInstrument == null) {
      return base;
    }
    final String mic;
    final String country;
    if (idStockexchange != null) {
      Stockexchange se = stockexchangeJpaRepository.findById(idStockexchange).orElse(null);
      mic = se != null ? se.getMic() : null;
      country = se != null ? se.getCountryCode() : null;
    } else {
      mic = null;
      country = null;
    }
    return base.stream().filter(fc -> fc.supports(mic, country, assetclassType, specInvInstrument))
        .collect(Collectors.toList());
  }

  @Override
  public List<ValueKeyHtmlSelectOptions> getAllFeedConnectorsAsKeyValue(FeedSupport feedSupport) {
    return feedConnectorbeans.stream().filter(f -> f.getSecuritycurrencyFeedSupport().containsKey(feedSupport))
        .sorted(Comparator.comparing(IFeedConnector::getReadableName, String::compareToIgnoreCase))
        .map(f -> new ValueKeyHtmlSelectOptions(f.getID(), f.getReadableName())).collect(Collectors.toList());
  }

  @Override
  @Transactional
  public S saveOnlyAttributes(final S securitycurrency, S existingEntity,
      final Set<Class<? extends Annotation>> updatePropertyLevelClasses) throws Exception {
    S createEditSecuritycurrency = existingEntity;
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    boolean historyAccessHasChanged = securitycurrency.getIdSecuritycurrency() == null && asyncHistoryquotes;
    checkAndClearConnectors(securitycurrency, existingEntity);
    S cloneSecuritycurrency = beforeSave(securitycurrency, existingEntity, user);
    List<DefectField> changedConnectors = List.of();
    if (existingEntity != null) {
      if (historyNeedToBeReloaded(securitycurrency, createEditSecuritycurrency)) {
        historyAccessHasChanged = true;
        createEditSecuritycurrency.setFullLoadTimestamp(null);
      }
      changedConnectors = changedConnectorFields(securitycurrency, createEditSecuritycurrency);
      DataHelper.updateEntityWithUpdatable(securitycurrency, createEditSecuritycurrency, updatePropertyLevelClasses);
      createEditSecuritycurrency.clearUnusedFields();
      // The client sends the retry counters back; a changed connector starts with a full retry budget anyway.
      for (DefectField field : changedConnectors) {
        field.resetRetry(createEditSecuritycurrency);
        // Field-based updates bypass the setters that normally discard a previous source's valuation time.
        if (field == DefectField.ID_CONNECTOR_INTRA) {
          createEditSecuritycurrency.setSTimestamp(createEditSecuritycurrency.getIntradayUpdateTime());
        }
      }
    } else {
      createEditSecuritycurrency = securitycurrency;
    }

    S beforSaveSecuritycurrency = SerializationUtils.clone(createEditSecuritycurrency);
    createEditSecuritycurrency = afterMainEntitySaved(getJpaRepository().save(createEditSecuritycurrency),
        beforSaveSecuritycurrency);
    afterSave(createEditSecuritycurrency, cloneSecuritycurrency, user, historyAccessHasChanged);
    if (existingEntity != null) {
      securitycurrencyDefectService.resolveAfterSave(createEditSecuritycurrency, changedConnectors);
    }
    return createEditSecuritycurrency;
  }

  /**
   * Returns the connector fields whose access the save changes, including a change to none.
   *
   * @param securitycurrency the instrument as sent by the client
   * @param existingEntity   the stored instrument before the changes are applied
   * @return the changed connector fields
   */
  private List<DefectField> changedConnectorFields(S securitycurrency, S existingEntity) {
    return Arrays.stream(DefectField.values())
        .filter(f -> f.isConnectorField() && isAccessChanged(f, securitycurrency, existingEntity)).toList();
  }

  /**
   * Whether the save changes from where the data of a connector field are loaded.
   *
   * @param field    the connector field
   * @param changed  the instrument with the values to be stored
   * @param existing the stored instrument
   * @return true when the field starts anew with a full retry budget
   */
  protected boolean isAccessChanged(DefectField field, S changed, S existing) {
    return field.connectorChanged(changed, existing);
  }

  /**
   * Checks the connectors of an instrument before it is saved and clears the URL extensions they do not use.
   *
   * <p>
   * The address of a connector is tested, for some providers with a request, only when the save changes it. Otherwise a
   * provider that refuses the requests of this server would block every other correction of the instrument; that a
   * stored connector delivers nothing is shown by the instrument defects.
   * </p>
   *
   * @param securitycurrency the instrument with the values to be stored
   * @param existingEntity   the stored instrument, null when all addresses are to be tested
   */
  protected void checkAndClearConnectors(final S securitycurrency, final S existingEntity) {
    checkGtNetSendAllowed(securitycurrency, genericConnectorDefJpaRepository.findByGtNetSendAllowedFalse());
    boolean testAll = existingEntity == null || isListingChanged(securitycurrency, existingEntity);
    for (DefectField field : DefectField.values()) {
      if (field.isConnectorField() && field.getValue(securitycurrency) != null) {
        IFeedConnector fc = getRegisteredConnector(field.getValue(securitycurrency), field.getFeedSupport());
        validateConnectorSupports(securitycurrency, fc, field.getFeedSupport());
        if (testAll || field.connectorChanged(securitycurrency, existingEntity)) {
          fc.checkAndClearSecuritycurrencyUrlExtend(securitycurrency, field.getFeedSupport());
        }
      }
    }
  }

  /**
   * Whether the save changes a value from which connectors build an address or which decides whether they test it.
   *
   * @param changed  the instrument with the values to be stored
   * @param existing the stored instrument
   * @return true when unchanged connectors have to be tested as well
   */
  protected abstract boolean isListingChanged(S changed, S existing);

  /**
   * Rejects an instrument that shares prices over GTNet while its history or its last price comes from a connector
   * whose prices must not be sent. The definitions decide and not the registered connectors, because the prices already
   * stored stay subject to the rule when the connector is deactivated.
   *
   * @param securitycurrency the instrument with the exchange settings to be stored
   * @param notAllowed       the connectors that do not allow sending
   * @throws DataViolationException naming the instrument and the connector concerned
   */
  protected void checkGtNetSendAllowed(final S securitycurrency, final List<GenericConnectorDef> notAllowed) {
    if (!securitycurrency.isGtNetHistoricalSend() && !securitycurrency.isGtNetLastpriceSend()) {
      return;
    }
    for (GenericConnectorDef def : notAllowed) {
      String idConnector = BaseFeedConnector.ID_PREFIX + def.getShortId();
      if (idConnector.equals(securitycurrency.getIdConnectorHistory())
          || idConnector.equals(securitycurrency.getIdConnectorIntra())) {
        throw new DataViolationException("name", "gt.gtnet.exchange.connector.send",
            new Object[] { securitycurrency.getName(), def.getReadableName() });
      }
    }
  }

  /**
   * Returns the connector registered under the given id for the feed capability. An unknown id, such as a deleted
   * generic connector, is rejected as a validation error of its field, so the instrument can be saved only with a valid
   * or an empty connector.
   *
   * @param idConnector the connector id of the instrument
   * @param fd          the feed capability of the field
   * @return the connector, never null
   * @throws DataViolationException when no connector with this id supports the capability
   */
  protected IFeedConnector getRegisteredConnector(String idConnector, FeedSupport fd) {
    IFeedConnector fc = ConnectorHelper.getConnectorByConnectorId(feedConnectorbeans, idConnector, fd);
    if (fc == null) {
      throw new DataViolationException(connectorFieldKey(fd), "gt.connector.subscription.failure",
          new Object[] { idConnector, fd.name() });
    }
    return fc;
  }

  private static String connectorFieldKey(FeedSupport slot) {
    return switch (slot) {
    case FS_HISTORY -> "id.connector.history";
    case FS_INTRA -> "id.connector.intra";
    case FS_DIVIDEND -> "id.connector.dividend";
    case FS_SPLIT -> "id.connector.split";
    };
  }

  /**
   * Enforces the {@link IFeedConnector#supports(String, String, AssetclassType, SpecialInvestmentInstruments)} check
   * for one connector slot on the given entity, gated by {@code gt.force.connector.match} >= 1. Throws
   * {@link DataViolationException} keyed by the slot ({@code id.connector.history/intra/dividend/split}) so the
   * frontend's validation-error pipeline can localize the message.
   *
   * <p>
   * Skipped silently in mode 0, or when the connector reference is unresolved (orphan connector id — already tolerated
   * elsewhere), or when the entity lacks the metadata to evaluate (no asset class / unresolvable stockexchange). The
   * (mic, country) tuple is derived from the security's stock exchange; for currency pairs the tuple is null and the
   * instrument flag is {@code CFD} when either leg is a supported cryptocurrency, {@code FOREX} otherwise.
   */
  protected void validateConnectorSupports(final S securitycurrency, IFeedConnector connector, FeedSupport slot) {
    if (connector == null || globalparametersService.getForceConnectorMatch() < 1) {
      return;
    }
    if (!ConnectorHelper.supportsInstrument(securitycurrency, connector)) {
      throw new DataViolationException(connectorFieldKey(slot), "gt.connector.unsupported.assetclass",
          new Object[] { connector.getReadableName() });
    }
  }

  protected S beforeSave(S securitycurrency, S existingEntity, User user) throws Exception {
    return null;
  }

  protected void afterSave(S securitycurrency, S cloneSecuritycurrency, User user, boolean historyAccessHasChanged) {
    if (historyAccessHasChanged) {
      reloadAsyncHistoryquotes(securitycurrency);
    }
  }

  protected S afterMainEntitySaved(S securitycurrency, S beforSaveSecuritycurrency) {
    return securitycurrency;
  }

  @Override
  public Set<Class<? extends Annotation>> getUpdatePropertyLevels(final S existingSecurity) {
    return existingSecurity == null ? Set.of(PropertySelectiveUpdatableOrWhenNull.class, PropertyAlwaysUpdatable.class)
        : Set.of(PropertySelectiveUpdatableOrWhenNull.class, PropertyAlwaysUpdatable.class);
  }

  protected ConnectorData<S> getConnectorData(final Integer idSecuritycurrency, final boolean isIntraday,
      SecurityCurrencypairJpaRepository<S> repository) {
    ConnectorData<S> ct = new ConnectorData<>(repository.getReferenceById(idSecuritycurrency));
    ct.idConnector = isIntraday ? ct.securitycurrency.getIdConnectorIntra()
        : ct.securitycurrency.getIdConnectorHistory();
    ct.feedConnector = ConnectorHelper.getConnectorByConnectorId(feedConnectorbeans, ct.idConnector,
        isIntraday ? FeedSupport.FS_INTRA : FeedSupport.FS_HISTORY);
    return ct;
  }

  protected static class ConnectorData<S extends Securitycurrency<S>> {

    public ConnectorData(S currencypair) {
      this.securitycurrency = currencypair;
    }

    public S securitycurrency;
    public String idConnector;
    public IFeedConnector feedConnector;
  }

}
