package grafioschtrader.connector.instrument.generic;

import static grafioschtrader.connector.instrument.generic.ConnectorDraftException.invalid;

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
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;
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
  private final GenericConnectorDefJpaRepository connectorDefs;
  private final DailyLimitService dailyLimits;
  private final EntityLimitService entityLimits;
  private final EntityManager entityManager;

  public ConnectorDraftService(ConnectorDraftValidator validator, ConnectorDraftCheckService checkService,
      GenericConnectorDefJpaRepository connectorDefs, DailyLimitService dailyLimits, EntityLimitService entityLimits,
      EntityManager entityManager) {
    this.validator = validator;
    this.checkService = checkService;
    this.connectorDefs = connectorDefs;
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
    GenericConnectorDef def = validator.toSavableDefinition(draft);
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
