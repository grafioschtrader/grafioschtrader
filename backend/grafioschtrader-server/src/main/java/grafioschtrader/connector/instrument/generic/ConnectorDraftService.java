package grafioschtrader.connector.instrument.generic;

import static grafioschtrader.connector.instrument.generic.ConnectorDraftException.invalid;

import java.util.Set;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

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
import grafioschtrader.repository.GenericConnectorDefJpaRepository;

/**
 * Saves the draft of a generic connector as an inactive connector of the user who asks. The limits are those of the
 * user interface; a check beforehand is not demanded, because a connector with an API key can be tried only after an
 * administrator entered the key.
 */
@Service
public class ConnectorDraftService {

  private static final String ENTITY_NAME = GenericConnectorDef.class.getSimpleName();

  private final ConnectorDraftValidator validator;
  private final ConnectorDraftCheckService checkService;
  private final GenericConnectorDefJpaRepository connectorDefs;
  private final DailyLimitService dailyLimits;
  private final EntityLimitService entityLimits;

  public ConnectorDraftService(ConnectorDraftValidator validator, ConnectorDraftCheckService checkService,
      GenericConnectorDefJpaRepository connectorDefs, DailyLimitService dailyLimits, EntityLimitService entityLimits) {
    this.validator = validator;
    this.checkService = checkService;
    this.connectorDefs = connectorDefs;
    this.dailyLimits = dailyLimits;
    this.entityLimits = entityLimits;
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
