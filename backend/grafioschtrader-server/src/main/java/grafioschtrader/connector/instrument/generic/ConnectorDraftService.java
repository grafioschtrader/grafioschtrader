package grafioschtrader.connector.instrument.generic;

import static grafioschtrader.connector.instrument.generic.ConnectorDraftException.invalid;

import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.DataHelper;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertySelectiveUpdatableOrWhenNull;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.service.DailyLimitService;
import grafiosch.service.EntityLimitService;
import grafiosch.types.OperationType;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.generic.ConnectorDefinitionExchange.Content;
import grafioschtrader.connector.instrument.generic.ConnectorOfferComparator.Comparison;
import grafioschtrader.connector.instrument.generic.ConnectorOfferComparator.OfferState;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.types.GTNetDefinitionState;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;

/**
 * Saves the draft of a generic connector as an inactive connector of the user who asks, and replaces it as long as it
 * is a draft. The limits are those of the user interface; a check beforehand is not demanded, because a connector with
 * an API key can be tried only after an administrator entered the key.
 */
@Service
public class ConnectorDraftService {

  private static final String ENTITY_NAME = GenericConnectorDef.class.getSimpleName();

  private final ConnectorDraftValidator validator;
  private final ConnectorDraftCheckService checkService;
  private final ConnectorDefinitionExchange exchange;
  private final ConnectorOfferComparator comparator;
  private final GenericConnectorDefJpaRepository connectorDefs;
  private final SecurityJpaRepository securities;
  private final CurrencypairJpaRepository currencypairs;
  private final DailyLimitService dailyLimits;
  private final EntityLimitService entityLimits;
  private final EntityManager entityManager;

  public ConnectorDraftService(ConnectorDraftValidator validator, ConnectorDraftCheckService checkService,
      ConnectorDefinitionExchange exchange, ConnectorOfferComparator comparator,
      GenericConnectorDefJpaRepository connectorDefs, SecurityJpaRepository securities,
      CurrencypairJpaRepository currencypairs, DailyLimitService dailyLimits, EntityLimitService entityLimits,
      EntityManager entityManager) {
    this.validator = validator;
    this.checkService = checkService;
    this.exchange = exchange;
    this.comparator = comparator;
    this.connectorDefs = connectorDefs;
    this.securities = securities;
    this.currencypairs = currencypairs;
    this.dailyLimits = dailyLimits;
    this.entityLimits = entityLimits;
    this.entityManager = entityManager;
  }

  /**
   * Saves a draft.
   *
   * @param draft the draft, complete with name and description
   * @param user  the user of the security context, who becomes the creator
   * @return the saved, inactive definition
   * @throws ConnectorDraftException                              when the draft breaks a rule or its short id is in use
   * @throws grafiosch.exceptions.LimitEntityTransactionException when the changes of the day are used up
   * @throws DataViolationException                               when the user has as many connectors as allowed
   */
  public GenericConnectorDef save(ConnectorDraft draft, User user) throws Exception {
    return save(draft, user, GTNetDefinitionState.OWN);
  }

  /**
   * Saves a connector a GTNet peer offers. It is as inactive and unused as any new one and does not share its prices.
   *
   * @param offered      the content of the offer
   * @param readableName the name, which is not exchanged
   * @param description  the description by language, which is not exchanged either
   * @param user         the user of the security context, who becomes the creator
   * @return the saved, inactive definition
   * @throws ConnectorDraftException                              when the connector cannot be taken over
   * @throws grafiosch.exceptions.LimitEntityTransactionException when the changes of the day are used up
   */
  public GenericConnectorDef saveFromPeer(Content offered, String readableName, Map<String, String> description,
      User user) throws Exception {
    requireState(comparator.compare(offered), OfferState.NEW, offered);
    return save(ConnectorDefinitionExchange.named(offered, readableName, description), user,
        GTNetDefinitionState.FROM_PEER);
  }

  private static void requireState(Comparison comparison, OfferState expected, Content offered) {
    if (comparison.state() != expected) {
      throw comparison.problem() == null ? invalid("shortId", "gt.connector.gtnet.changed", offered.draft().shortId())
          : comparison.problem();
    }
  }

  private GenericConnectorDef save(ConnectorDraft draft, User user, GTNetDefinitionState gtNetDefState)
      throws Exception {
    GenericConnectorDef def = validator.toSavableDefinition(draft);
    def.setGtNetDefState(gtNetDefState);
    checkService.checkShortId(def.getShortId());
    DataHelper.setEmptyStringToNullOrRemoveTraillingSpaces(def);
    dailyLimits.check(user, ENTITY_NAME, 1);
    // Not the SecurityException of the user interface: an assistant would be told that the object is not the user's
    if (!entityLimits.fitsWithinLimit(user, LimitKeyConfig.KEY_GENERIC_CONNECTOR_DEF, null, 1)) {
      throw new DataViolationException("generic.connector.def", "gt.connector.draft.max.connectors", null);
    }
    GenericConnectorDef saved = insert(def);
    dailyLimits.log(user.getIdUser(), ENTITY_NAME, OperationType.ADD, 1);
    return saved;
  }

  /** Whether the user can still change the connector by {@link #update}. */
  public boolean isChangeable(GenericConnectorDef def, User user) {
    return StoredConnectorDraft.isChangeable(def, user);
  }

  /**
   * Reads a stored connector as a draft, the starting point of a change.
   *
   * @param shortId the short id of a connector the user can still change
   * @param user    the user who asks
   * @throws ConnectorDraftException when there is no such connector or the user cannot change it any more
   */
  @Transactional(readOnly = true)
  public ConnectorDraft read(String shortId, User user) {
    GenericConnectorDef stored = find(shortId);
    StoredConnectorDraft.requireChangeable(stored, user);
    return StoredConnectorDraft.toDraft(stored);
  }

  /**
   * Replaces a stored connector by a draft. What the draft leaves out is removed or gets its default value. Only
   * whether its prices may be sent over GTNet stays, because a draft does not know that setting. The connector is
   * locked meanwhile, so that an administrator cannot activate it between the check and the change.
   *
   * @param draft the complete draft; its short id names the connector
   * @param user  the user of the security context, who must have created the connector
   * @return the saved, still inactive definition
   * @throws ConnectorDraftException                              when the draft breaks a rule or the connector cannot
   *                                                              be changed any more
   * @throws grafiosch.exceptions.LimitEntityTransactionException when the changes of the day are used up
   */
  @Transactional(rollbackFor = Exception.class)
  public GenericConnectorDef update(ConnectorDraft draft, User user) throws Exception {
    GenericConnectorDef changed = validator.toSavableDefinition(draft);
    GenericConnectorDef stored = find(changed.getShortId());
    entityManager.refresh(stored, LockModeType.PESSIMISTIC_WRITE);
    StoredConnectorDraft.requireChangeable(stored, user);
    StoredConnectorDraft.requireSameDomain(stored, changed);
    DataHelper.setEmptyStringToNullOrRemoveTraillingSpaces(changed);
    dailyLimits.check(user, ENTITY_NAME, 1);
    changed.setGtNetSendAllowed(stored.isGtNetSendAllowed());
    keepEndpointIds(changed, stored);
    GenericConnectorDef saved = connectorDefs.saveOnlyAttributes(changed, stored,
        connectorDefs.getUpdatePropertyLevels(stored));
    dailyLimits.log(user.getIdUser(), ENTITY_NAME, OperationType.UPDATE, 1);
    return saved;
  }

  /**
   * Replaces the common fields, the headers and the offered endpoints of a connector by those of a GTNet peer. The
   * name, the description, the activation, the release of its prices and every endpoint the peer does not offer stay.
   *
   * <p>
   * The own content is compared with the one the administrator has seen by its fingerprint, because a changed endpoint
   * or field mapping does not change the version of the connector. The caller reloads the connectors afterwards.
   * </p>
   *
   * @param offered            the content of the offer
   * @param idGenericConnector the own connector
   * @param ownFingerprint     of the own content the differences were shown for
   * @param user               the administrator of the security context
   * @return the saved definition
   * @throws ConnectorDraftException                              when the own connector has changed meanwhile or the
   *                                                              offer does not fit to it
   * @throws grafiosch.exceptions.LimitEntityTransactionException when the changes of the day are used up
   */
  @Transactional(rollbackFor = Exception.class)
  public GenericConnectorDef updateFromPeer(Content offered, Integer idGenericConnector, String ownFingerprint,
      User user) throws Exception {
    String shortId = offered.draft().shortId();
    // The lock comes first, so that everything read after it is the state no other change can alter any more
    GenericConnectorDef stored = connectorDefs.findLocked(idGenericConnector)
        .filter(def -> def.getShortId().equals(shortId))
        .orElseThrow(() -> invalid("shortId", "gt.connector.draft.not.found", shortId));
    Comparison comparison = comparator.compare(offered);
    requireState(comparison, OfferState.DIFFERENT, offered);
    if (!comparison.ownFingerprint().equals(ownFingerprint)) {
      throw invalid("shortId", "gt.connector.gtnet.changed", shortId);
    }
    dailyLimits.check(user, ENTITY_NAME, 1);
    GenericConnectorDef changed = exchange.merge(stored, exchange.content(stored), offered);
    DataHelper.setEmptyStringToNullOrRemoveTraillingSpaces(changed);
    changed.setGtNetSendAllowed(stored.isGtNetSendAllowed());
    keepEndpointIds(changed, stored);
    GenericConnectorDef saved = connectorDefs.saveOnlyAttributes(changed, stored,
        connectorDefs.getUpdatePropertyLevels(stored));
    saved.setGtNetDefState(GTNetDefinitionState.FROM_PEER);
    saved = connectorDefs.saveAndFlush(saved);
    if (saved.isActivated()) {
      String idConnector = BaseFeedConnector.ID_PREFIX + shortId;
      currencypairs.resetRetryCountersByConnector(idConnector);
      securities.resetRetryCountersByConnector(idConnector, LocalDate.now());
    }
    dailyLimits.log(user.getIdUser(), ENTITY_NAME, OperationType.UPDATE, 1);
    return saved;
  }

  private GenericConnectorDef find(String shortId) {
    return connectorDefs.findByShortId(shortId)
        .orElseThrow(() -> invalid("shortId", "gt.connector.draft.not.found", shortId));
  }

  /**
   * An endpoint for the same prices is changed instead of replaced: the new row would be written before the old one is
   * deleted, which the unique key of the table refuses.
   */
  private static void keepEndpointIds(GenericConnectorDef changed, GenericConnectorDef stored) {
    Function<GenericConnectorEndpoint, String> kind = endpoint -> endpoint.getFeedSupport() + " "
        + endpoint.getInstrumentType();
    Map<String, Integer> ids = stored.getEndpoints().stream()
        .collect(Collectors.toMap(kind, GenericConnectorEndpoint::getIdEndpoint));
    changed.getEndpoints().forEach(endpoint -> endpoint.setIdEndpoint(ids.get(kind.apply(endpoint))));
  }

  /** Two requests can pass the check of the short id together; the unique key of the table then stops the second. */
  private GenericConnectorDef insert(GenericConnectorDef def) throws Exception {
    try {
      return connectorDefs.saveOnlyAttributes(def, null,
          Set.of(PropertySelectiveUpdatableOrWhenNull.class, PropertyAlwaysUpdatable.class));
    } catch (DataIntegrityViolationException e) {
      if (connectorDefs.findByShortId(def.getShortId()).isPresent()) {
        throw invalid("shortId", "gt.connector.draft.short.id.exists", def.getShortId());
      }
      throw e;
    }
  }
}
