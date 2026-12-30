package grafioschtrader.defect;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import grafiosch.BaseConstants;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.common.DateBusinessHelper;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.generic.GenericFeedConnectorFactory;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.SecuritycurrencyDefect;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository.ConnectorUsage;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository.MissingConnectorRow;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository.RetryExhaustedRow;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository.StalePriceRow;
import grafioschtrader.repository.SecuritycurrencyDefectResearchJpaRepository;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.DefectCause;

/**
 * Collects the defects of instruments whose repair needs a user, and removes stored defects once a save of the
 * instrument repairs them.
 *
 * <p>
 * Stored defects come from {@code securitycurrency_defect}, written by a migration that removed a connector or by a
 * job. Four causes are computed on every call: a price connector that is not set although the instrument is quoted on
 * the market, or a dividend connector that is not set although the security has a distribution frequency
 * ({@link DefectCause#CONNECTOR_MISSING}), a connector whose retry counter has reached its limit
 * ({@link DefectCause#RETRY_EXHAUSTED}), a connector id that is not an activated connector of this instance for the
 * field and the kind of instrument ({@link DefectCause#CONNECTOR_UNAVAILABLE}), and a history connector that has
 * delivered no price for longer than {@code gt.defect.stale.days} ({@link DefectCause#PRICE_STALE}). Per instrument and
 * field at most one defect is reported: a stored one before {@code CONNECTOR_UNAVAILABLE} before
 * {@code RETRY_EXHAUSTED} before {@code PRICE_STALE}; {@code CONNECTOR_MISSING} excludes the other computed ones.
 * </p>
 *
 * <p>
 * Every user sees the defective public instruments and the private securities of the own tenant, an administrator no
 * others. Securities whose {@code active_to_date} lies before today (UTC) and instruments in {@code bankrupt_security}
 * never appear.
 * </p>
 */
@Service
public class SecuritycurrencyDefectService {

  /** Non-investable indices include monthly series, so their prices are out of date only after this many periods. */
  private static final int STALE_FACTOR_INDEX = 3;

  @Autowired
  private SecuritycurrencyDefectJpaRepository securitycurrencyDefectJpaRepository;

  @Autowired
  private SecuritycurrencyDefectResearchJpaRepository securitycurrencyDefectResearchJpaRepository;

  @Autowired
  private GlobalparametersService globalparametersService;

  @Autowired(required = false)
  private List<IFeedConnector> feedConnectors = new ArrayList<>();

  /** Lazy, because the factory reaches the instrument services, whose save calls this service. */
  @Autowired
  @Lazy
  private GenericFeedConnectorFactory genericFeedConnectorFactory;

  /** Lazy, because the save of a security calls this service; used only for the data provider links. */
  @Autowired
  @Lazy
  private SecurityJpaRepository securityJpaRepository;

  /** Lazy, because the save of a currency pair calls this service; used only for the data provider links. */
  @Autowired
  @Lazy
  private CurrencypairJpaRepository currencypairJpaRepository;

  /**
   * Returns every visible defective instrument with its defects, ordered by name.
   *
   * @param user the caller, whose tenant decides about private securities and whose rights decide about dismissal
   * @return the defective instruments
   */
  public InstrumentDefectList getVisibleDefects(User user) {
    return new InstrumentDefectList(collectGroups(user, null));
  }

  /**
   * Returns the defects of one instrument after checking that the caller may see it.
   *
   * @param user               the caller
   * @param idSecuritycurrency the instrument
   * @return the instrument with its defects; the list of defects is empty when it has none
   * @throws SecurityException when the instrument does not exist or is a private security of another tenant
   */
  public InstrumentDefectGroup getDefectGroup(User user, Integer idSecuritycurrency) {
    Securitycurrency<?> securitycurrency = loadVisibleInstrument(user, idSecuritycurrency);
    List<InstrumentDefectGroup> groups = collectGroups(user, idSecuritycurrency);
    return groups.isEmpty() ? toGroup(securitycurrency, List.of()) : groups.getFirst();
  }

  /**
   * Dismisses a stored defect, for example a false alarm of job 43. A later job or migration may record it again.
   * Computed defects cannot be dismissed; deleting a row that is already gone is no error.
   *
   * @param user               the caller, who needs the right to edit the instrument
   * @param idSecuritycurrency the instrument
   * @param field              column name of the field, one of {@link DefectField}
   */
  public void dismiss(User user, Integer idSecuritycurrency, String field) {
    Securitycurrency<?> securitycurrency = loadVisibleInstrument(user, idSecuritycurrency);
    if (DefectField.fromColumn(field).isEmpty()) {
      throw new DataViolationException("defect.field", "gt.defect.field.invalid", new Object[] { field });
    }
    if (!UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, securitycurrency)) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    securitycurrencyDefectJpaRepository.deleteDefect(idSecuritycurrency, field);
  }

  /**
   * Deletes the stored defect of one field regardless of its state, for a job that finds the field working again.
   *
   * @param idSecuritycurrency the instrument
   * @param field              the defect field
   */
  public void clear(Integer idSecuritycurrency, DefectField field) {
    securitycurrencyDefectJpaRepository.deleteDefect(idSecuritycurrency, field.getColumn());
  }

  /**
   * Deletes the stored defects that a save of the instrument has repaired: a connector field that is set again, a
   * missing dividend connector of a security that can no longer have one, a product link that differs from the broken
   * one, and every defect of a security that is no longer active. Deletes the result of a research as well when it no
   * longer fits the security. Called in the transaction of the save.
   *
   * @param saved             the instrument as it was saved
   * @param changedConnectors the connector fields whose connector or URL extension the save has changed
   */
  public void resolveAfterSave(Securitycurrency<?> saved, Collection<DefectField> changedConnectors) {
    Integer id = saved.getIdSecuritycurrency();
    boolean inactive = saved instanceof Security s && s.getActiveToDate() != null
        && s.getActiveToDate().isBefore(today());
    if (saved instanceof Security security) {
      deleteOutdatedResearch(security, inactive || changedConnectors.contains(DefectField.ID_CONNECTOR_HISTORY));
    }
    List<SecuritycurrencyDefect> stored = securitycurrencyDefectJpaRepository.findByIdSecuritycurrency(id);
    if (stored.isEmpty()) {
      return;
    }
    for (SecuritycurrencyDefect defect : stored) {
      if (inactive || DefectField.fromColumn(defect.getField()).map(f -> isResolved(f, defect, saved)).orElse(false)) {
        securitycurrencyDefectJpaRepository.deleteDefect(id, defect.getField());
      }
    }
  }

  /** A result explains the prices of one connector, ISIN and exchange; with another one it would mislead. */
  private void deleteOutdatedResearch(Security security, boolean outdated) {
    securitycurrencyDefectResearchJpaRepository.findByIdSecuritycurrency(security.getIdSecuritycurrency())
        .filter(row -> outdated || DefectResearchService.isObsolete(row, security))
        .ifPresent(securitycurrencyDefectResearchJpaRepository::delete);
  }

  private boolean isResolved(DefectField field, SecuritycurrencyDefect defect, Securitycurrency<?> saved) {
    if (field.isConnectorField()) {
      return field.getValue(saved) != null
          || field == DefectField.ID_CONNECTOR_DIVIDEND && saved instanceof Security s && !s.canHaveDividendConnector();
    }
    return !Objects.equals(DefectField.trimToNull(field.getValue(saved)), DefectField.trimToNull(defect.getOldValue()));
  }

  /**
   * Loads an instrument after checking that the caller may see it.
   *
   * @throws SecurityException when the instrument does not exist or is a private security of another tenant
   */
  Securitycurrency<?> loadVisibleInstrument(User user, Integer idSecuritycurrency) {
    List<Securitycurrency<?>> found = securitycurrencyDefectJpaRepository.findInstruments(List.of(idSecuritycurrency));
    if (found.isEmpty() || !isVisible(user, found.getFirst())) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    return found.getFirst();
  }

  private static boolean isVisible(User user, Securitycurrency<?> securitycurrency) {
    return isComplete(securitycurrency) && (!(securitycurrency instanceof Security s) || s.getIdTenantPrivate() == null
        || s.getIdTenantPrivate().equals(user.getIdTenant()));
  }

  /**
   * Hibernate can instantiate the subtype from the discriminator even when its joined row is missing. Such a base row
   * has no editable instrument and lacks the mandatory fields needed to build provider links or to ask a provider.
   */
  private static boolean isComplete(Securitycurrency<?> securitycurrency) {
    if (securitycurrency instanceof Currencypair cp) {
      return DefectField.trimToNull(cp.getFromCurrency()) != null && DefectField.trimToNull(cp.getToCurrency()) != null;
    }
    return securitycurrency instanceof Security s && s.getName() != null;
  }

  private List<InstrumentDefectGroup> collectGroups(User user, Integer idSecuritycurrency) {
    Set<Integer> storedIds = new HashSet<>();
    Map<Integer, Map<String, InstrumentDefect>> defects = collectDefects(user.getIdTenant(), idSecuritycurrency,
        storedIds);
    if (defects.isEmpty()) {
      return List.of();
    }
    List<InstrumentDefectGroup> groups = new ArrayList<>();
    Map<Integer, LocalDate> lastHistoryDates = lastHistoryDates(defects);
    for (Securitycurrency<?> sc : securitycurrencyDefectJpaRepository
        .findInstruments(new ArrayList<>(defects.keySet()))) {
      if (!isVisible(user, sc)) {
        continue;
      }
      boolean mayEdit = storedIds.contains(sc.getIdSecuritycurrency())
          && UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, sc);
      groups.add(toGroup(sc,
          defects.get(sc.getIdSecuritycurrency()).values().stream()
              .map(d -> d.withLastSuccessDate(lastSuccessDate(d, sc, lastHistoryDates)))
              .map(d -> d.detectedTime != null && mayEdit ? d.asDismissible() : d).toList()));
    }
    groups.sort(
        Comparator.comparing((InstrumentDefectGroup g) -> g.name, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)));
    return groups;
  }

  /**
   * The defective fields of an instrument without the links of its context menu, which need a logged-in user. A
   * background task can therefore ask as well.
   *
   * @param user               the user whose tenant decides about private securities
   * @param idSecuritycurrency the instrument
   * @return the defective fields, empty when the instrument has no defect or is not visible
   */
  Set<DefectField> defectFields(User user, Integer idSecuritycurrency) {
    return collectDefects(user.getIdTenant(), idSecuritycurrency, new HashSet<>()).values().stream()
        .flatMap(byField -> byField.keySet().stream()).map(DefectField::fromColumn).flatMap(Optional::stream)
        .collect(Collectors.toSet());
  }

  /**
   * The public securities with a valid ISIN and the currency pairs whose history, intraday or dividend connector is
   * defective, ordered by name. Needs no logged-in user, so that a background task can ask as well.
   *
   * @param idSecuritycurrency optional instrument, null for all
   * @return the instruments with the defects of these connectors
   */
  Map<Securitycurrency<?>, List<InstrumentDefect>> publicConnectorDefects(Integer idSecuritycurrency) {
    Map<Integer, Map<String, InstrumentDefect>> defects = collectDefects(null, idSecuritycurrency, new HashSet<>());
    defects.values().forEach(byField -> byField.keySet().retainAll(Set.of(DefectField.ID_CONNECTOR_HISTORY.getColumn(),
        DefectField.ID_CONNECTOR_INTRA.getColumn(), DefectField.ID_CONNECTOR_DIVIDEND.getColumn())));
    defects.values().removeIf(Map::isEmpty);
    if (defects.isEmpty()) {
      return Map.of();
    }
    Map<Integer, LocalDate> lastHistoryDates = lastHistoryDates(defects);
    Map<Securitycurrency<?>, List<InstrumentDefect>> result = new LinkedHashMap<>();
    securitycurrencyDefectJpaRepository.findInstruments(new ArrayList<>(defects.keySet())).stream()
        .filter(sc -> isComplete(sc)
            && (sc instanceof Currencypair || sc instanceof Security s && SecurityActionHintService.isEligible(s)))
        .sorted(Comparator.comparing(Securitycurrency::getName, String.CASE_INSENSITIVE_ORDER))
        .forEach(sc -> result.put(sc,
            defects.get(sc.getIdSecuritycurrency()).values().stream()
                .map(defect -> defect.withLastSuccessDate(lastSuccessDate(defect, sc, lastHistoryDates)))
                .sorted(Comparator.comparing(defect -> defect.field)).toList()));
    return result;
  }

  /**
   * The public securities whose defects a security action could explain. Needs no logged-in user.
   *
   * @return their ids
   */
  public List<Integer> publicSecuritiesWithConnectorDefect() {
    return publicConnectorDefects(null).keySet().stream().filter(Security.class::isInstance)
        .map(Securitycurrency::getIdSecuritycurrency).toList();
  }

  /** Collects the defects by instrument and field; the ids of the instruments with a stored one go to storedIds. */
  private Map<Integer, Map<String, InstrumentDefect>> collectDefects(Integer idTenant, Integer idSecuritycurrency,
      Set<Integer> storedIds) {
    LocalDate today = today();
    Map<Integer, Map<String, InstrumentDefect>> defects = new LinkedHashMap<>();
    for (SecuritycurrencyDefect d : securitycurrencyDefectJpaRepository.findVisibleStoredDefects(today, idTenant,
        idSecuritycurrency)) {
      storedIds.add(d.getIdSecuritycurrency());
      defects.computeIfAbsent(d.getIdSecuritycurrency(), _ -> new LinkedHashMap<>()).put(d.getField(),
          new InstrumentDefect(d.getField(), causeOfStored(d), d.getOldValue(), d.getOldUrlExtend(),
              d.getDetectedTime(), null, false));
    }
    addMissingConnectors(defects, today, idTenant, idSecuritycurrency);
    addUnavailableConnectors(defects, today, idTenant, idSecuritycurrency);
    addRetryExhausted(defects, today, idTenant, idSecuritycurrency);
    addStalePrices(defects, today, idTenant, idSecuritycurrency);
    return defects;
  }

  /** Newest history quote delivered by the connector of each instrument that has a defect of its history connector. */
  private Map<Integer, LocalDate> lastHistoryDates(Map<Integer, Map<String, InstrumentDefect>> defects) {
    List<Integer> ids = defects.entrySet().stream()
        .filter(e -> e.getValue().containsKey(DefectField.ID_CONNECTOR_HISTORY.getColumn())).map(Map.Entry::getKey)
        .toList();
    Map<Integer, LocalDate> dates = new HashMap<>();
    if (!ids.isEmpty()) {
      for (Object[] row : securitycurrencyDefectJpaRepository.findLastConnectorHistoryDates(ids)) {
        dates.put(((Number) row[0]).intValue(), DateBusinessHelper.toLocalDate(row[1]));
      }
    }
    return dates;
  }

  /** The last day the field of the defect still worked; only the two price fields know one. */
  private static LocalDate lastSuccessDate(InstrumentDefect defect, Securitycurrency<?> sc,
      Map<Integer, LocalDate> lastHistoryDates) {
    if (DefectField.ID_CONNECTOR_HISTORY.getColumn().equals(defect.field)) {
      return lastHistoryDates.get(sc.getIdSecuritycurrency());
    }
    if (DefectField.ID_CONNECTOR_INTRA.getColumn().equals(defect.field) && sc.getSTimestamp() != null) {
      return sc.getSTimestamp().toLocalDate();
    }
    return null;
  }

  /** A stored defect of the same field stays, because it still knows the connector that was removed. */
  private void addMissingConnectors(Map<Integer, Map<String, InstrumentDefect>> defects, LocalDate today,
      Integer idTenant, Integer idSecuritycurrency) {
    for (MissingConnectorRow row : securitycurrencyDefectJpaRepository.findMissingConnectorDefects(today, idTenant,
        idSecuritycurrency)) {
      defects.computeIfAbsent(row.getIdSecuritycurrency(), _ -> new LinkedHashMap<>()).putIfAbsent(row.getField(),
          new InstrumentDefect(row.getField(), DefectCause.CONNECTOR_MISSING, null, null, null, null, false));
    }
    String field = DefectField.ID_CONNECTOR_DIVIDEND.getColumn();
    securitycurrencyDefectJpaRepository.findDistributingWithoutDividendConnector(today, idTenant, idSecuritycurrency)
        .stream()
        // A bond or a CFD has a distribution frequency too, but its form offers no dividend connector
        .filter(Security::canHaveDividendConnector)
        .forEach(security -> defects.computeIfAbsent(security.getIdSecuritycurrency(), _ -> new LinkedHashMap<>())
            .putIfAbsent(field,
                new InstrumentDefect(field, DefectCause.CONNECTOR_MISSING, null, null, null, null, false)));
  }

  private void addUnavailableConnectors(Map<Integer, Map<String, InstrumentDefect>> defects, LocalDate today,
      Integer idTenant, Integer idSecuritycurrency) {
    for (ConnectorUsage usage : securitycurrencyDefectJpaRepository.findConnectorUsages()) {
      Optional<DefectField> field = DefectField.fromColumn(usage.getField());
      if (field.isEmpty() || isAvailable(field.get(), usage.getIdConnector(), "C".equals(usage.getDtype()))) {
        continue;
      }
      for (Integer id : securitycurrencyDefectJpaRepository.findVisibleIdsByConnector(today, idTenant,
          idSecuritycurrency, usage.getField(), usage.getIdConnector(), usage.getDtype())) {
        defects.computeIfAbsent(id, _ -> new LinkedHashMap<>()).putIfAbsent(usage.getField(), new InstrumentDefect(
            usage.getField(), DefectCause.CONNECTOR_UNAVAILABLE, usage.getIdConnector(), null, null, null, false));
      }
    }
  }

  private void addRetryExhausted(Map<Integer, Map<String, InstrumentDefect>> defects, LocalDate today, Integer idTenant,
      Integer idSecuritycurrency) {
    for (RetryExhaustedRow row : securitycurrencyDefectJpaRepository.findRetryExhaustedDefects(today, idTenant,
        idSecuritycurrency, globalparametersService.getMaxHistoryRetry(), globalparametersService.getMaxIntraRetry(),
        globalparametersService.getMaxDividendRetry(), globalparametersService.getMaxSplitRetry())) {
      defects.computeIfAbsent(row.getIdSecuritycurrency(), _ -> new LinkedHashMap<>()).putIfAbsent(row.getField(),
          new InstrumentDefect(row.getField(), DefectCause.RETRY_EXHAUSTED, row.getIdConnector(), null, null,
              row.getRetryCount(), false));
    }
  }

  /** Called last, because every other cause of the same field explains more than prices that are out of date. */
  private void addStalePrices(Map<Integer, Map<String, InstrumentDefect>> defects, LocalDate today, Integer idTenant,
      Integer idSecuritycurrency) {
    int staleDays = globalparametersService.getDefectStaleDays();
    if (staleDays <= 0) {
      return;
    }
    String field = DefectField.ID_CONNECTOR_HISTORY.getColumn();
    for (StalePriceRow row : securitycurrencyDefectJpaRepository.findStalePriceDefects(today, idTenant,
        idSecuritycurrency, today.minusDays(staleDays), today.minusDays((long) STALE_FACTOR_INDEX * staleDays))) {
      defects.computeIfAbsent(row.getIdSecuritycurrency(), _ -> new LinkedHashMap<>()).putIfAbsent(field,
          new InstrumentDefect(field, DefectCause.PRICE_STALE, row.getIdConnector(), null, null, null, false));
    }
  }

  /**
   * Tells whether the connector id is an activated connector of this instance that supports the field and the kind of
   * instrument. A deleted generic connector and a connector whose API key was removed both fail this check.
   */
  private boolean isAvailable(DefectField field, String idConnector, boolean currencypair) {
    return instanceConnectors().stream()
        .anyMatch(fc -> fc.getID().equals(idConnector) && fc.isActivated()
            && fc.getSecuritycurrencyFeedSupport().containsKey(field.getFeedSupport())
            && (currencypair ? fc.supportsCurrency() : fc.supportsSecurity()));
  }

  /**
   * Returns the connectors of this instance: the programmed ones and the generic ones registered at runtime. The
   * injected list holds the programmed connectors only.
   *
   * @return all connectors of this instance, activated or not
   */
  List<IFeedConnector> instanceConnectors() {
    List<IFeedConnector> connectors = new ArrayList<>(feedConnectors);
    connectors.addAll(genericFeedConnectorFactory.getRegisteredConnectors());
    return connectors;
  }

  private DefectCause causeOfStored(SecuritycurrencyDefect defect) {
    if (DefectField.PRODUCT_LINK.getColumn().equals(defect.getField())) {
      return DefectCause.PRODUCT_LINK_BROKEN;
    }
    if (DefectField.ID_CONNECTOR_DIVIDEND.getColumn().equals(defect.getField()) && defect.getOldValue() == null) {
      return DefectCause.DIVIDEND_CONNECTOR_MISSING;
    }
    return DefectCause.CONNECTOR_REMOVED;
  }

  /**
   * Builds the group of an instrument with the hyperlinks its context menu offers: trading place, product and the
   * historical and intraday data at the data provider, the latter two created as in the watchlist.
   */
  private InstrumentDefectGroup toGroup(Securitycurrency<?> sc, List<InstrumentDefect> defects) {
    if (sc instanceof Security s) {
      InstrumentDefectGroup group = new InstrumentDefectGroup(s.getIdSecuritycurrency(), "S", s.getName(), s.getIsin(),
          s.getCurrency(), s.getIdTenantPrivate(), s.getTickerSymbol(), s.getStockexchangeLink(), s.getProductLink(),
          defects);
      securityJpaRepository.setSecuritycurrencyHistoricalDownloadLink(s, group);
      securityJpaRepository.setSecuritycurrencyIntradayDownloadLink(s, group);
      return group;
    }
    Currencypair cp = (Currencypair) sc;
    InstrumentDefectGroup group = new InstrumentDefectGroup(cp.getIdSecuritycurrency(), "C", cp.getName(), null,
        cp.getToCurrency(), null, null, cp.getStockexchangeLink(), null, defects);
    currencypairJpaRepository.setSecuritycurrencyHistoricalDownloadLink(cp, group);
    currencypairJpaRepository.setSecuritycurrencyIntradayDownloadLink(cp, group);
    return group;
  }

  private static LocalDate today() {
    return LocalDate.now(ZoneOffset.UTC);
  }
}
