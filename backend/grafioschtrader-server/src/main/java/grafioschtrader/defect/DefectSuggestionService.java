package grafioschtrader.defect;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafioschtrader.connector.ConnectorHelper;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.gtnet.GTNetSecurityLookupService;
import grafioschtrader.gtnet.PeerListing;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.gtnet.model.SecurityGtnetLookupRequest;
import grafioschtrader.gtnet.model.SecurityGtnetLookupResponse;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.SecurityActionType;

/**
 * Offers corrections for the defects of a public security. For a security that a recorded ISIN change or merger has
 * replaced and that nobody needs any more, this installation suggests its end to an administrator, and no other
 * instance is asked. Otherwise it asks the other GTNet instances how they load the security and offers what they use:
 * connectors and product links for defective fields, and the security actions, mergers or the earlier end they recorded
 * for the security as a whole. Kept apart from {@link SecuritycurrencyDefectService}, which the save of an instrument
 * calls, so that the save does not depend on GTNet.
 *
 * <p>
 * ISIN, ticker and currency of a private security never leave this instance: a private security, a currency pair and a
 * security without currency or without both ISIN and ticker get no suggestions of other instances, and neither does any
 * security while no other instance offers security metadata.
 * </p>
 */
@Service
public class DefectSuggestionService {

  private final SecuritycurrencyDefectService securitycurrencyDefectService;
  private final GTNetSecurityLookupService gtNetSecurityLookupService;
  private final GlobalparametersService globalparametersService;
  private final SecurityActionJpaRepository securityActionJpaRepository;
  private final SecurityEndService securityEndService;

  public DefectSuggestionService(SecuritycurrencyDefectService securitycurrencyDefectService,
      GTNetSecurityLookupService gtNetSecurityLookupService, GlobalparametersService globalparametersService,
      SecurityActionJpaRepository securityActionJpaRepository, SecurityEndService securityEndService) {
    this.securitycurrencyDefectService = securitycurrencyDefectService;
    this.gtNetSecurityLookupService = gtNetSecurityLookupService;
    this.globalparametersService = globalparametersService;
    this.securityActionJpaRepository = securityActionJpaRepository;
    this.securityEndService = securityEndService;
  }

  /**
   * Returns every visible defective instrument and, for each, whether corrections can be requested.
   *
   * @param user the caller
   * @return the defective instruments with {@code venuesAvailable} and {@code suggestionsAvailable}
   */
  public InstrumentDefectList getVisibleDefects(User user) {
    InstrumentDefectList list = securitycurrencyDefectService.getVisibleDefects(user);
    complete(user, list.groups);
    return list;
  }

  /**
   * Returns the defects of one instrument with the same fields as in the list of all defective instruments.
   *
   * @param user               the caller
   * @param idSecuritycurrency the instrument
   * @return the instrument with its defects; the list of defects is empty when it has none
   * @throws SecurityException when the instrument does not exist or is a private security of another tenant
   */
  public InstrumentDefectGroup getDefectGroup(User user, Integer idSecuritycurrency) {
    InstrumentDefectGroup group = securitycurrencyDefectService.getDefectGroup(user, idSecuritycurrency);
    complete(user, List.of(group));
    return group;
  }

  /**
   * Returns the corrections for the defects of one security. The end suggested by this installation is the whole answer
   * when there is one, because no connector helps a replaced security. Otherwise the GTNet lookup runs once for all
   * defects of the security.
   *
   * @param user               the caller
   * @param idSecuritycurrency the instrument
   * @return the suggestions; empty when GTNet cannot be asked for this instrument or knows nothing better
   * @throws SecurityException when the instrument does not exist or is a private security of another tenant
   */
  public List<DefectSuggestion> getSuggestions(User user, Integer idSecuritycurrency) {
    Securitycurrency<?> instrument = securitycurrencyDefectService.loadVisibleInstrument(user, idSecuritycurrency);
    if (!(instrument instanceof Security security) || security.getIdTenantPrivate() != null) {
      return List.of();
    }
    List<InstrumentDefect> defects = securitycurrencyDefectService.getDefectGroup(user, idSecuritycurrency).defects;
    if (defects.isEmpty()) {
      return List.of();
    }
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    // By the instrument, because the same ISIN may exist in several currencies
    List<SecurityAction> localActions = securityActionJpaRepository
        .findBySecurityOld_IdSecuritycurrencyInOrderByActionDateAsc(List.of(idSecuritycurrency));
    Optional<SecurityAction> replacement = replacement(localActions, today);
    boolean needed = replacement.isPresent() && securityEndService.isNeeded(idSecuritycurrency, today);
    if (replacement.isPresent() && !needed && UserAccessHelper.isAdmin(user)) {
      Optional<LocalDate> end = securityEndService.endDate(security, replacement.get().getActionDate(), today);
      if (end.isPresent()) {
        return List.of(DefectSuggestion.ofLocalEnd(end.get()));
      }
    }
    if (!isSearchable(security.getCurrency(), security.getIsin(), security.getTickerSymbol())
        || !gtNetSecurityLookupService.hasSecurityMetadataSuppliers()) {
      return List.of();
    }
    List<DefectSuggestion> suggestions = suggestionsOfPeers(security, defects, localActions, today);
    if (needed) {
      suggestions.removeIf(suggestion -> suggestion.kind == DefectSuggestionKind.ACTIVE_TO_DATE);
    }
    return suggestions;
  }

  /**
   * What the other GTNet instances answered about a security.
   *
   * @param listings   how they carry the security
   * @param unanswered number of asked instances that did not answer
   */
  record PeerAnswers(List<PeerListing> listings, int unanswered) {
  }

  /**
   * Asks the other GTNet instances about a public security. Needs no logged-in user.
   *
   * @param security    the security, checked to be public
   * @param askedBefore ids of the instances that were asked for its state by the dataset
   * @return the answers; empty when no instance can be asked
   */
  PeerAnswers askPeers(Security security, Set<Integer> askedBefore) {
    if (security.getIdTenantPrivate() != null
        || !isSearchable(security.getCurrency(), security.getIsin(), security.getTickerSymbol())
        || !gtNetSecurityLookupService.hasSecurityMetadataSuppliers()) {
      return new PeerAnswers(List.of(), 0);
    }
    SecurityGtnetLookupResponse response = gtNetSecurityLookupService.lookupSecurity(requestFor(security), askedBefore);
    return new PeerAnswers(DefectSuggestionFilter.listings(security, response.getSecurities(), retryLimits()),
        response.getPeersQueried() - response.getPeersResponded());
  }

  /**
   * The days on which recorded ISIN changes and mergers have replaced securities.
   *
   * @param idSecuritycurrencies the securities
   * @param today                the current day; an action of this day or later has not replaced a security yet
   * @return the action dates by security, without the securities that nothing has replaced
   */
  Map<Integer, LocalDate> replacementDates(List<Integer> idSecuritycurrencies, LocalDate today) {
    return replacements(idSecuritycurrencies, today).entrySet().stream()
        .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().getActionDate()));
  }

  private List<SecurityGtnetLookupDTO> hitsOfPeers(Security security) {
    return gtNetSecurityLookupService.lookupSecurity(requestFor(security)).getSecurities();
  }

  private static SecurityGtnetLookupRequest requestFor(Security security) {
    return new SecurityGtnetLookupRequest(DefectField.trimToNull(security.getIsin()), security.getCurrency(),
        DefectField.trimToNull(security.getTickerSymbol()));
  }

  private DefectSuggestionFilter.RetryLimits retryLimits() {
    return new DefectSuggestionFilter.RetryLimits(globalparametersService.getMaxHistoryRetry(),
        globalparametersService.getMaxIntraRetry(), globalparametersService.getMaxDividendRetry(),
        globalparametersService.getMaxSplitRetry());
  }

  private List<DefectSuggestion> connectorSuggestions(Security security, List<InstrumentDefect> defects,
      List<SecurityGtnetLookupDTO> hits) {
    return DefectSuggestionFilter.suggest(security, defects, hits, (field, id) -> accepts(security, field, id),
        retryLimits());
  }

  private List<DefectSuggestion> suggestionsOfPeers(Security security, List<InstrumentDefect> defects,
      List<SecurityAction> localActions, LocalDate today) {
    List<SecurityGtnetLookupDTO> hits = hitsOfPeers(security);
    List<DefectSuggestion> suggestions = new ArrayList<>(connectorSuggestions(security, defects, hits));
    boolean mergerRecordedLocally = localActions.stream()
        .anyMatch(local -> local.getActionType() == SecurityActionType.MERGER);
    suggestions.addAll(DefectSuggestionFilter.suggestReplacements(security, hits,
        action -> localActions.stream()
            .anyMatch(local -> action.identifies(local.getActionType(), local.getIsinOld(), local.getActionDate())),
        mergerRecordedLocally, today));
    return suggestions;
  }

  /** Adds to the instruments whether their trading venues and corrections for them can be requested. */
  private void complete(User user, List<InstrumentDefectGroup> groups) {
    groups.forEach(group -> group.setVenuesAvailable(TradingVenueService.isAvailable(group)));
    List<InstrumentDefectGroup> publicSecurities = groups.stream()
        .filter(g -> "S".equals(g.dtype) && g.idTenantPrivate == null && !g.defects.isEmpty()).toList();
    if (publicSecurities.isEmpty()) {
      return;
    }
    boolean suppliers = gtNetSecurityLookupService.hasSecurityMetadataSuppliers();
    Set<Integer> endable = UserAccessHelper.isAdmin(user) ? endableIds(publicSecurities) : Set.of();
    publicSecurities.forEach(g -> g.setSuggestionsAvailable(
        endable.contains(g.idSecuritycurrency) || suppliers && isSearchable(g.currency, g.isin, g.tickerSymbol)));
  }

  /** The securities among the given ones whose end this installation suggests; one query finds the replaced ones. */
  private Set<Integer> endableIds(List<InstrumentDefectGroup> groups) {
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    return replacements(groups.stream().map(g -> g.idSecuritycurrency).toList(), today).entrySet().stream()
        .filter(e -> !securityEndService.isNeeded(e.getKey(), today) && securityEndService
            .endDate(e.getValue().getSecurityOld(), e.getValue().getActionDate(), today).isPresent())
        .map(Map.Entry::getKey).collect(Collectors.toSet());
  }

  private Map<Integer, SecurityAction> replacements(List<Integer> idSecuritycurrencies, LocalDate today) {
    if (idSecuritycurrencies.isEmpty()) {
      return Map.of();
    }
    Map<Integer, List<SecurityAction>> actions = securityActionJpaRepository
        .findBySecurityOld_IdSecuritycurrencyInOrderByActionDateAsc(idSecuritycurrencies).stream()
        .collect(Collectors.groupingBy(a -> a.getSecurityOld().getIdSecuritycurrency()));
    Map<Integer, SecurityAction> replacements = new HashMap<>();
    actions.forEach((id, ofSecurity) -> replacement(ofSecurity, today).ifPresent(a -> replacements.put(id, a)));
    return replacements;
  }

  /** The ISIN change or merger that has replaced the security; a spin-off leaves its parent in place. */
  private static Optional<SecurityAction> replacement(List<SecurityAction> actionsOfSecurity, LocalDate today) {
    return actionsOfSecurity.stream()
        .filter(
            a -> a.getActionType() == SecurityActionType.ISIN_CHANGE || a.getActionType() == SecurityActionType.MERGER)
        .filter(a -> a.getActionDate().isBefore(today)).findFirst();
  }

  private static boolean isSearchable(String currency, String isin, String tickerSymbol) {
    return DefectField.trimToNull(currency) != null
        && (DefectField.trimToNull(isin) != null || DefectField.trimToNull(tickerSymbol) != null);
  }

  /**
   * Whether the save of the security would accept the connector in the field: activated, supporting the field and
   * securities, and from {@code gt.force.connector.match >= 1} on supporting the exchange and asset class.
   */
  boolean accepts(Security security, DefectField field, String idConnector) {
    boolean forceMatch = globalparametersService.getForceConnectorMatch() >= 1;
    return securitycurrencyDefectService.instanceConnectors().stream()
        .anyMatch(fc -> fc.getID().equals(idConnector) && fc.isActivated()
            && fc.getSecuritycurrencyFeedSupport().containsKey(field.getFeedSupport()) && fc.supportsSecurity()
            && (!forceMatch || ConnectorHelper.supportsInstrument(security, fc)));
  }
}
