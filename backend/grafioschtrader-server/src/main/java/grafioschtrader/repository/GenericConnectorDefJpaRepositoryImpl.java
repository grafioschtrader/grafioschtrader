package grafioschtrader.repository;

import java.lang.annotation.Annotation;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.DataHelper;
import grafiosch.common.LockedWhenUsed;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertySelectiveUpdatableOrWhenNull;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.BaseRepositoryImpl;
import grafiosch.repository.RepositoryHelper;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.generic.ConnectorDefinitionExchange;
import grafioschtrader.connector.instrument.generic.GenericConnectorApiKeys;
import grafioschtrader.connector.instrument.generic.GenericUrlExtensionTemplate;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.GenericConnectorFieldMapping;
import grafioschtrader.entities.GenericConnectorHttpHeader;
import grafioschtrader.types.TickerBuildStrategy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;

/**
 * Implementation of custom repository methods for GenericConnectorDef. Handles selective attribute updates based on
 * connector activation state, usage-based permission validation, and wires bidirectional parent references before
 * persisting.
 */
public class GenericConnectorDefJpaRepositoryImpl extends BaseRepositoryImpl<GenericConnectorDef>
    implements GenericConnectorDefJpaRepositoryCustom {

  /** One endpoint per feed support: history, intraday, dividend and split. */
  private static final int MAX_ENDPOINTS = 4;

  /** Request headers of a single connector. Generous for an HTTP client, far below a usable flooding vector. */
  private static final int MAX_HTTP_HEADERS = 20;

  /** Column or JSON path mappings of one endpoint. */
  private static final int MAX_FIELD_MAPPINGS = 40;

  @Autowired
  private GenericConnectorDefJpaRepository genericConnectorDefJpaRepository;

  @Autowired
  private GenericConnectorApiKeys genericConnectorApiKeys;

  @Autowired
  private ConnectorDefinitionExchange connectorDefinitionExchange;

  @PersistenceContext
  private EntityManager entityManager;

  @Override
  public Optional<GenericConnectorDef> findLocked(Integer idGenericConnector) {
    GenericConnectorDef earlier = entityManager.find(GenericConnectorDef.class, idGenericConnector,
        LockModeType.PESSIMISTIC_WRITE);
    if (earlier == null) {
      return Optional.empty();
    }
    entityManager.detach(earlier);
    return Optional.ofNullable(
        entityManager.find(GenericConnectorDef.class, idGenericConnector, LockModeType.PESSIMISTIC_WRITE));
  }

  /**
   * Saves the definition. When its prices must not be sent over GTNet, sending is switched off in the same transaction
   * for every instrument using it, so none keeps sharing prices the connector no longer allows.
   */
  @Override
  @Transactional(rollbackFor = Exception.class)
  public GenericConnectorDef saveOnlyAttributes(final GenericConnectorDef entity,
      final GenericConnectorDef existingEntity, final Set<Class<? extends Annotation>> updatePropertyLevelClasses)
      throws Exception {
    grafioschtrader.service.YamlConfigurationValidation.requireValid(
        grafioschtrader.service.YamlConfigurationValidation.Format.TOKENS, entity.getTokenConfigYaml(),
        "token.config.yaml");

    if (existingEntity == null) {
      genericConnectorApiKeys.checkNewShortId(entity.getShortId());
      keepInactiveUnlessAdmin(entity);
    }
    validateCollectionSizes(entity);
    normalizeUrlExtensionTemplates(entity);
    validateUrlExtensionTemplates(entity);

    // Usage-based permission check for non-admin users
    if (existingEntity != null) {
      User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
      if (!UserAccessHelper.hasHigherPrivileges(user)) {
        validateUsageBasedPermissions(entity, existingEntity);
      }
      // Before the collections are replaced, because the content is compared with the stored one
      existingEntity.setGtNetDefState(connectorDefinitionExchange.stateAfterSave(existingEntity, entity, user));
    }

    keepEverUsedSuccessfully(entity, existingEntity);
    if (existingEntity != null) {
      // Sync nested collections that updateEntityWithUpdatable cannot handle
      existingEntity.getEndpoints().clear();
      existingEntity.getEndpoints().addAll(entity.getEndpoints());
      existingEntity.getHttpHeaders().clear();
      existingEntity.getHttpHeaders().addAll(entity.getHttpHeaders());
      // Wire parent references to the managed entity
      setParentReferences(existingEntity);
    } else {
      setParentReferences(entity);
    }
    GenericConnectorDef saved = RepositoryHelper.saveOnlyAttributes(genericConnectorDefJpaRepository, entity,
        existingEntity, updatePropertyLevelClasses);
    if (!saved.isGtNetSendAllowed()) {
      genericConnectorDefJpaRepository.disableGtNetSend(BaseFeedConnector.ID_PREFIX + saved.getShortId(),
          LocalDateTime.now());
    }
    return saved;
  }

  @Override
  public Set<Class<? extends Annotation>> getUpdatePropertyLevels(final GenericConnectorDef existingEntity) {
    if (existingEntity.isActivated()) {
      return Set.of(PropertyAlwaysUpdatable.class);
    }
    return Set.of(PropertySelectiveUpdatableOrWhenNull.class, PropertyAlwaysUpdatable.class);
  }

  /**
   * Only an administrator activates a connector. A new definition is saved as it was posted, so the activation asked
   * for by any other user is ignored; an update never changes it.
   *
   * @param entity the posted definition of a new connector
   */
  private void keepInactiveUnlessAdmin(GenericConnectorDef entity) {
    if (entity.isActivated()
        && !UserAccessHelper.isAdmin((User) SecurityContextHolder.getContext().getAuthentication().getDetails())) {
      entity.setActivated(false);
    }
  }

  /**
   * Bounds the cascaded child collections of one request. The parent carries a daily budget of its own, but the three
   * collections below are {@code CascadeType.ALL} without a {@code @Size}, so a single accepted request could insert an
   * arbitrary number of rows into {@code generic_connector_endpoint}, {@code generic_connector_http_header} and
   * {@code generic_connector_field_mapping}.
   *
   * <p>
   * The counts are structural rather than administrator-tunable - they follow from what a connector definition can
   * meaningfully hold - so they are constants here and not {@code entity_limit} keys.
   * </p>
   *
   * @param entity the posted connector definition, before any child row is written
   * @throws DataViolationException when a collection exceeds its cap
   */
  private void validateCollectionSizes(GenericConnectorDef entity) {
    checkSize(entity.getEndpoints(), MAX_ENDPOINTS, "generic.connector.endpoint", "gt.connector.endpoint.too.many");
    checkSize(entity.getHttpHeaders(), MAX_HTTP_HEADERS, "generic.connector.http.header",
        "gt.connector.http.header.too.many");
    if (entity.getEndpoints() != null) {
      for (GenericConnectorEndpoint endpoint : entity.getEndpoints()) {
        checkSize(endpoint.getFieldMappings(), MAX_FIELD_MAPPINGS, "generic.connector.field.mapping",
            "gt.connector.field.mapping.too.many");
      }
    }
  }

  private void checkSize(List<?> collection, int max, String field, String messageKey) {
    if (collection != null && collection.size() > max) {
      throw new DataViolationException(field, messageKey, new Object[] { max });
    }
  }

  /**
   * Turns a blank URL extension rule into null and strips any other. The string normalisation of the update path
   * reaches the fields of the definition only, not those of its endpoints.
   */
  private void normalizeUrlExtensionTemplates(GenericConnectorDef entity) {
    if (entity.getEndpoints() != null) {
      for (GenericConnectorEndpoint endpoint : entity.getEndpoints()) {
        String template = endpoint.getUrlExtensionTemplate();
        endpoint.setUrlExtensionTemplate(template == null || template.isBlank() ? null : template.strip());
      }
    }
  }

  /**
   * A URL extension rule is allowed only at a security endpoint whose ticker is the URL extension, and it must consist
   * of the known placeholders and the allowed characters alone.
   *
   * @throws DataViolationException when a rule is set at another endpoint or is malformed
   */
  private void validateUrlExtensionTemplates(GenericConnectorDef entity) {
    if (entity.getEndpoints() == null) {
      return;
    }
    for (GenericConnectorEndpoint endpoint : entity.getEndpoints()) {
      String template = endpoint.getUrlExtensionTemplate();
      if (template != null) {
        if (!"SECURITY".equals(endpoint.getInstrumentType())
            || endpoint.getTickerBuildStrategy() != TickerBuildStrategy.URL_EXTEND) {
          throw new DataViolationException("url.extension.template",
              "gt.connector.url.extension.template.not.applicable", null);
        }
        if (!GenericUrlExtensionTemplate.isValid(template)) {
          throw new DataViolationException("url.extension.template", "gt.connector.url.extension.template.invalid",
              new Object[] { template });
        }
      }
    }
  }

  /**
   * {@code ever_used_successfully} is a one-way flag set only when data was fetched through the endpoint, so the value
   * of a request is ignored for every user: an existing endpoint keeps its stored flag, a new one starts unused.
   *
   * @param entity         the posted definition, whose endpoints replace the stored ones
   * @param existingEntity the stored definition, null on create
   */
  private void keepEverUsedSuccessfully(GenericConnectorDef entity, GenericConnectorDef existingEntity) {
    if (entity.getEndpoints() == null) {
      return;
    }
    Map<Integer, Boolean> stored = existingEntity == null ? Map.of()
        : existingEntity.getEndpoints().stream().filter(ep -> ep.getIdEndpoint() != null).collect(Collectors
            .toMap(GenericConnectorEndpoint::getIdEndpoint, GenericConnectorEndpoint::isEverUsedSuccessfully));
    for (GenericConnectorEndpoint endpoint : entity.getEndpoints()) {
      endpoint.setEverUsedSuccessfully(
          endpoint.getIdEndpoint() != null && stored.getOrDefault(endpoint.getIdEndpoint(), false));
    }
  }

  /**
   * Validates that a non-admin creator respects usage-based locks. When any endpoint has been used successfully, the
   * creator cannot change def-level fields or HTTP headers. Used endpoints themselves cannot be modified or deleted.
   */
  private void validateUsageBasedPermissions(GenericConnectorDef incoming, GenericConnectorDef existing) {
    boolean anyEndpointUsed = existing.getEndpoints().stream()
        .anyMatch(GenericConnectorEndpoint::isEverUsedSuccessfully);

    if (anyEndpointUsed) {
      validateNoDefOrHeaderChanges(incoming, existing);
    }
    validateNoUsedEndpointChanges(incoming, existing);
  }

  /**
   * Compares def-level fields (via {@link LockedWhenUsed} annotation) and HTTP headers between incoming and existing.
   * Throws if any differ.
   */
  private void validateNoDefOrHeaderChanges(GenericConnectorDef incoming, GenericConnectorDef existing) {
    if (!DataHelper.areAnnotatedFieldsEqual(incoming, existing, LockedWhenUsed.class)
        || !headersEqual(incoming.getHttpHeaders(), existing.getHttpHeaders())) {
      throw new DataViolationException("generic.connector.def", "gt.connector.def.locked", null);
    }
  }

  /**
   * Checks that used endpoints in existing are still present in incoming and their {@link LockedWhenUsed} config fields
   * have not changed.
   */
  private void validateNoUsedEndpointChanges(GenericConnectorDef incoming, GenericConnectorDef existing) {
    for (GenericConnectorEndpoint existingEp : existing.getEndpoints()) {
      if (!existingEp.isEverUsedSuccessfully()) {
        continue;
      }
      GenericConnectorEndpoint incomingEp = incoming.getEndpoints().stream()
          .filter(ep -> existingEp.getIdEndpoint() != null && existingEp.getIdEndpoint().equals(ep.getIdEndpoint()))
          .findFirst().orElse(null);
      if (incomingEp == null || !DataHelper.areAnnotatedFieldsEqual(incomingEp, existingEp, LockedWhenUsed.class)) {
        throw new DataViolationException("generic.connector.endpoint", "gt.connector.endpoint.locked", null);
      }
    }
  }

  private boolean headersEqual(List<GenericConnectorHttpHeader> a, List<GenericConnectorHttpHeader> b) {
    if (a == null && b == null)
      return true;
    if (a == null || b == null)
      return false;
    if (a.size() != b.size())
      return false;
    for (int i = 0; i < a.size(); i++) {
      if (!Objects.equals(a.get(i).getHeaderName(), b.get(i).getHeaderName())
          || !Objects.equals(a.get(i).getHeaderValue(), b.get(i).getHeaderValue())) {
        return false;
      }
    }
    return true;
  }

  /**
   * Sets bidirectional parent references on child entities after deserialization. Jackson does not set the @JsonIgnore
   * back-references, so we must wire them manually before persisting.
   */
  private void setParentReferences(GenericConnectorDef connectorDef) {
    if (connectorDef.getEndpoints() != null) {
      for (GenericConnectorEndpoint endpoint : connectorDef.getEndpoints()) {
        endpoint.setGenericConnectorDef(connectorDef);
        if (endpoint.getFieldMappings() != null) {
          for (GenericConnectorFieldMapping mapping : endpoint.getFieldMappings()) {
            mapping.setEndpoint(endpoint);
          }
        }
      }
    }
    if (connectorDef.getHttpHeaders() != null) {
      for (GenericConnectorHttpHeader header : connectorDef.getHttpHeaders()) {
        header.setGenericConnectorDef(connectorDef);
      }
    }
  }
}
