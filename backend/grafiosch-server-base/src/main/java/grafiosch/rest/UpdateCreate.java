package grafiosch.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.UndeclaredThrowableException;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertySelectiveUpdatableOrWhenNull;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.Auditable;
import grafiosch.entities.BaseID;
import grafiosch.entities.EntityLimit;
import grafiosch.entities.ProposeChangeEntity;
import grafiosch.entities.ProposeTransientTransfer;
import grafiosch.entities.TenantBase;
import grafiosch.entities.TenantBaseID;
import grafiosch.entities.User;
import grafiosch.entities.UserBaseID;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.ResourceNotFoundException;
import grafiosch.limit.LimitKeyRegistry;
import grafiosch.repository.ProposeChangeEntityJpaRepository;
import grafiosch.service.ProposeChangeService;
import grafiosch.types.OperationType;
import grafiosch.types.ProposeDataChangeState;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.validation.Valid;

//@formatter:off
/**
 * Abstract REST controller for creating and updating entities of type {@code T}.
 * It handles common concerns such as:
 * <ul>
 * <li>JSON request/response handling.</li>
 * <li>User authentication and authorization.</li>
 * <li>Tenant-based and user-based data access control.</li>
 * <li>Entity validation.</li>
 * <li>Proposal mechanism for changes made by users without direct edit rights.</li>
 * <li>Daily limits for CRUD operations.</li>
 * <li>Audit logging for create, update, and delete operations.</li>
 * </ul>
 * Subclasses must implement {@link #getUpdateCreateJpaRepository()} to provide
 * the specific JPA repository for the entity type {@code T}.
 *
 * @param <T> The type of the entity, which must extend {@link BaseID}.
 */
//@formatter:on
public abstract class UpdateCreate<T extends BaseID<Integer>> extends DailyLimitUpdCreateLogger<T> {

  @PersistenceContext
  private EntityManager entityManager;

  @Autowired
  private ProposeChangeService proposeChangeService;

  @Autowired
  private PlatformTransactionManager transactionManager;

  @Autowired
  protected ProposeChangeEntityJpaRepository proposeChangeEntityJpaRepository;

  private final Logger log = LoggerFactory.getLogger(this.getClass());

  protected abstract UpdateCreateJpaRepository<T> getUpdateCreateJpaRepository();

  /**
   * Request for a new entity. The new URI-location of the created record is not returned.
   */
  @PostMapping(produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<T> create(@Valid @RequestBody T entity) throws Exception {
    return createEntity(entity);
  }

  /**
   * Request for update entity.
   */
  @PutMapping(produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<T> update(@Valid @RequestBody final T entity) throws Exception {
    return updateEntity(entity);
  }

  /**
   * Create entity
   *
   * @param entity The entity to be created.
   * @return ResponseEntity containing the created entity or an error status.
   * @throws Exception If any error occurs during entity creation.
   */
  protected ResponseEntity<T> createEntity(T entity) throws Exception {
    log.debug("Create Entity : {}", entity);
    DataHelper.setEmptyStringToNullOrRemoveTraillingSpaces(entity);
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (entity.getId() != null) {
      return ResponseEntity.badRequest().header("Failure", "Cannot create Entity with existing ID").body(null);
    }

    if (entity instanceof TenantBaseID) {
      if (entity instanceof TenantBase) {
        // User can have only one Tenant
        if (user.getIdTenant() != null) {
          throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
        }
      } else {
        entity = checkAndSetEntityWithTenant(entity, user);
      }
    } else {
      if (entity instanceof UserBaseID) {
        checkAndSetEntityWithUser(entity, user);
      }
      checkDailyLimitOnCRUDOperations(entity, user);
      final Auditable rightsEntity = getRightsEntityForCreate(entity);
      if (rightsEntity != null) {
        final boolean hasRights = UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, rightsEntity);
        if (((ProposeTransientTransfer) entity).getIdProposeRequest() != null) {
          return acceptNewEntity(user, entity, rightsEntity, hasRights);
        } else if (!hasRights) {
          validateBeforeProposal(entity);
          proposeNewEntity(entity);
          logAddUpdDel(user.getIdUser(), entity, OperationType.ADD);
          // Without an id the client recognizes that nothing but a request was saved
          return ResponseEntity.ok().body(entity);
        }
      }
    }
    // Unlike the daily check this runs for tenant-owned and shared entities alike: shared data such as Security or
    // Assetclass now carries a lifetime cap counted by created_by, which the tenant-only branch would never reach.
    checkFlatMaxLimitOnCreate(entity, user);
    final T result = getUpdateCreateJpaRepository().saveOnlyAttributes(entity, null,
        Set.of(PropertySelectiveUpdatableOrWhenNull.class, PropertyAlwaysUpdatable.class));

    logAddUpdDel(user.getIdUser(), result, OperationType.ADD);
    if (entity instanceof EntityLimit entityLimit && entityLimit.getIdProposeRequest() != null) {
      // An EntityLimit can carry a proposal request without an existing EntityLimit, because the user who caused it
      // produces only a proposal on a non existing entity.
      updateEntity(entity);
    }
    return ResponseEntity.ok().body(result);
  }

  /**
   * Accepts the request of another user to create an entity. The new entity and the decision are saved together, so a
   * request that was refused at the same time leaves no entity behind.
   *
   * @param user         the user who accepts the request
   * @param entity       the entity to be created, carrying the id of the request
   * @param rightsEntity the parent of the new entity that carries the rights
   * @param hasRights    whether the user may decide on the request
   * @return ResponseEntity containing the created entity
   * @throws Exception if the request can not be accepted or saving fails
   */
  private ResponseEntity<T> acceptNewEntity(User user, T entity, Auditable rightsEntity, boolean hasRights)
      throws Exception {
    if (!hasRights) {
      throw proposalNotDecidable();
    }
    checkFlatMaxLimitOnCreate(entity, user);
    final T result = decideProposalInTransaction(() -> {
      ProposeChangeEntity proposeChangeEntity = getOpenProposal(entity, null, rightsEntity.getId());
      T saved = getUpdateCreateJpaRepository().saveOnlyAttributes(entity, null,
          Set.of(PropertySelectiveUpdatableOrWhenNull.class, PropertyAlwaysUpdatable.class));
      saveAccepted(proposeChangeEntity, entity);
      return saved;
    });
    logAddUpdDel(user.getIdUser(), result, OperationType.ADD);
    return ResponseEntity.ok().body(result);
  }

  /**
   * Returns the parent entity that carries the rights to create the entity. Override it when a user without rights on
   * the parent shall submit a data change request instead of creating the entity.
   *
   * @param entity the entity to be created
   * @return the parent carrying the rights, or null when every user may create the entity directly
   */
  protected Auditable getRightsEntityForCreate(T entity) {
    return null;
  }

  /**
   * Records the request to create an entity. Must be implemented together with {@link #getRightsEntityForCreate}.
   *
   * @param entity the proposed entity
   * @throws Exception if the request can not be saved
   */
  protected void proposeNewEntity(T entity) throws Exception {
    throw new UnsupportedOperationException();
  }

  /**
   * Checks the entity before a data change request is saved, so that the user who submits it sees an error and not the
   * recipient. Does nothing by default.
   *
   * @param entity the entity with the proposed values
   * @throws Exception if the entity could not be saved in this state
   */
  protected void validateBeforeProposal(T entity) throws Exception {
  }

  /**
   * Returns the entity whose creator may change the given entity and decides on data change requests for it. Override it
   * when the rights depend on a parent entity.
   *
   * @param entity the entity as supplied by the client
   * @return the entity carrying the rights
   */
  protected Auditable getRightsEntity(T entity) {
    return (Auditable) entity;
  }

  /**
   * Enforces the lifetime cap guarding this entity, if one is registered for it.
   *
   * <p>
   * The key is looked up by assignability rather than by class identity, so a subclass is counted against its parent's
   * cap — a {@code Securitycashaccount} now counts against the {@code Cashaccount} limit, which the previous identity
   * comparison silently missed.
   * </p>
   *
   * @param entity the entity about to be created
   * @param user   the acting user
   * @throws SecurityException when the cap is reached
   */
  private void checkFlatMaxLimitOnCreate(T entity, User user) {
    LimitKeyRegistry.findFlatMaxForEntity(entity.getClass()).ifPresent(registration -> {
      if (!entityLimitService.fitsWithinLimit(user, registration.limitKey(), null, 1)) {
        throw new SecurityException(BaseConstants.LIMIT_SECURITY_BREACH);
      }
    });
  }

  /**
   * Update entity
   *
   * @param entity The entity to be updated.
   * @return ResponseEntity containing the updated entity or an error status.
   * @throws Exception If any error occurs during entity update.
   */
  protected ResponseEntity<T> updateEntity(final T entity) throws Exception {
    log.debug("Update Entity : {}", entity);
    DataHelper.setEmptyStringToNullOrRemoveTraillingSpaces(entity);
    T existingEntity = null;
    ResponseEntity<T> resultEntity = null;

    if (entity.getId() == null) {
      return create(entity);
    }
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (entity instanceof ProposeChangeEntity) {
      // A proposal is being rejected/updated here (accepting runs through the target entity's resource).
      // Only an admin/all-edit user or the owner of the referenced entity may act on it, mirroring the read-side
      // rule in ProposeChangeEntityJpaRepositoryImpl.getProposeChangeEntityWithEntity. Note: ProposeUserTask (the
      // other ProposeRequest subclass) has its own reject endpoint and is not handled here.
      resultEntity = updateProposeChangeEntity(user, (ProposeChangeEntity) entity);
    } else if (entity instanceof TenantBaseID) {
      existingEntity = checkAndSetEntityWithTenant(entity, user);
      resultEntity = updateSaveEntity(entity, existingEntity);
      logAddUpdDel(user.getIdUser(), entity.getClass().getSimpleName(), OperationType.UPDATE);
    } else if (entity instanceof Auditable) {
      // It runs always here for auditable, also in a case of a proposal.
      if (UserAccessHelper.hasHigherPrivileges(user)) {
        // User with "admin" and "all edit" rights can change every entity
        resultEntity = checkProposeChangeAndSave(user, entity, getRightsEntity(entity), true);
      } else {
        resultEntity = checkProposeChangeAndSave(user, entity, getRightsEntity(entity), false);
      }
      logAddUpdDel(user.getIdUser(), entity, OperationType.UPDATE);
    } else if (entity instanceof UserBaseID) {
      existingEntity = checkAndSetEntityWithUser(entity, user);
      resultEntity = updateSaveEntity(entity, existingEntity);
      logAddUpdDel(user.getIdUser(), entity.getClass().getSimpleName(), OperationType.UPDATE);
    } else {
      // Special implementation, for example rights are checked by a parent entity
      resultEntity = updateSpecialEntity(user, entity);
    }
    return resultEntity;
  }

  /**
   * Handles the reject/update of a {@link ProposeChangeEntity}. This is the path a refused proposal takes (accepting a
   * proposal runs through the target entity's resource instead). Access is restricted to users with higher privileges
   * (admin / all-edit) or the owner of the referenced entity, mirroring the read-side rule in
   * {@code ProposeChangeEntityJpaRepositoryImpl.getProposeChangeEntityWithEntity}. Only the reject-related fields
   * ({@code dataChangeState}, {@code noteAcceptReject}) of the stored row are updated; identity and target fields are
   * never taken from the client payload.
   *
   * @param user   The user performing the rejection/update.
   * @param entity The proposal as supplied by the client.
   * @return ResponseEntity containing the updated proposal.
   * @throws Exception         If any error occurs during saving.
   * @throws SecurityException If the user is not allowed to act on the proposal.
   */
  @SuppressWarnings("unchecked")
  protected ResponseEntity<T> updateProposeChangeEntity(User user, ProposeChangeEntity entity) throws Exception {
    ProposeChangeEntity existing = proposeChangeEntityJpaRepository.findById(entity.getId())
        .orElseThrow(() -> new ResourceNotFoundException(entity.getId()));

    if (!UserAccessHelper.hasHigherPrivileges(user) && !user.getIdUser().equals(existing.getIdOwnerEntity())) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    if (existing.getDataChangeState() != ProposeDataChangeState.OPEN) {
      throw proposalNotDecidable();
    }

    // This is exclusively the reject path; accepting a proposal runs through the target entity's resource. The
    // client-supplied state is ignored so an owner cannot forge ACCEPTED (handled without applying the change) or OPEN.
    existing.setDataChangeState(ProposeDataChangeState.REJECT);
    existing.setNoteAcceptReject(entity.getNoteAcceptReject());
    T existingAsT = (T) existing;
    ResponseEntity<T> resultEntity = decideProposalInTransaction(() -> updateSaveEntity(existingAsT, existingAsT));

    logAddUpdDel(user.getIdUser(), existingAsT, OperationType.UPDATE);
    return resultEntity;
  }

  /**
   * Placeholder for special entity update logic. Subclasses can override this to implement custom update behavior for
   * specific entity types not covered by the general logic.
   *
   * @param user   The user performing the update.
   * @param entity The entity to be updated.
   * @return ResponseEntity containing the updated entity or an error status.
   * @throws Exception                     If any error occurs during the special update.
   * @throws UnsupportedOperationException By default, if not overridden.
   *
   */
  protected ResponseEntity<T> updateSpecialEntity(User user, T entity) throws Exception {
    T existingEntity = getUpdateCreateJpaRepository().findById(entity.getId()).orElse(null);
    if (existingEntity == null) {
      return ResponseEntity.notFound().build();
    }
    return updateSaveEntity(entity, existingEntity);
  }

  /**
   * Saves the entity (either new or existing) to the repository. Only attributes marked with specified update property
   * levels are saved.
   *
   * @param entity         The entity with new values.
   * @param existingEntity The existing entity from the database (can be null for new entities).
   * @return ResponseEntity containing the saved entity.
   * @throws Exception If any error occurs during saving.
   */
  protected ResponseEntity<T> updateSaveEntity(T entity, T existingEntity) throws Exception {
    final T result = getUpdateCreateJpaRepository().saveOnlyAttributes(entity, existingEntity,
        getUpdateCreateJpaRepository().getUpdatePropertyLevels(existingEntity));
    return ResponseEntity.ok().body(result);
  }

  /**
   * Checks if a proposal change is required or if the user has direct editing rights, then proceeds to save or propose
   * the changes.
   *
   * @param user                The user performing the operation.
   * @param entity              The entity with new values.
   * @param parentEntity        The auditable parent entity.
   * @param hasHigherPrivileges Flag indicating if the user has administrative or higher privileges.
   * @return ResponseEntity containing the updated entity or the existing entity if a proposal was created.
   * @throws Exception If any error occurs.
   */
  protected ResponseEntity<T> checkProposeChangeAndSave(final User user, T entity, Auditable parentEntity,
      boolean hasHigherPrivileges) throws Exception {
    ResponseEntity<T> result = null;
    checkDailyLimitOnCRUDOperations(entity, user);

    T existingEntity = getUpdateCreateJpaRepository().findById(entity.getId()).orElse(null);
    // Since existingEntity will be updated with new Data a detach of the entity is
    // required otherwise version will not work as expected
    entityManager.detach(existingEntity);

    if (hasHigherPrivileges || hasRightsForEditingEntity(user, entity, existingEntity, parentEntity)) {
      // user can change its own created entity
      result = changeEntityWithPossibleProposals(user, entity, existingEntity);
    } else if (((ProposeTransientTransfer) entity).getIdProposeRequest() != null) {
      // The user decides on a request, but lost the rights in the meantime. That must not become another request.
      throw proposalNotDecidable();
    } else {
      validateBeforeProposal(entity);
      return createProposaleChangeResponse(entity, existingEntity, parentEntity);
    }
    return result;
  }

  /**
   * Handles changes to an entity, including accepting existing proposals if applicable.
   *
   * @param userAtWork     The user performing the change.
   * @param entity         The entity with new values.
   * @param existingEntity The existing entity from the database.
   * @return ResponseEntity containing the updated entity.
   * @throws Exception If any error occurs.
   */
  protected ResponseEntity<T> changeEntityWithPossibleProposals(final User userAtWork, T entity, T existingEntity)
      throws Exception {
    ResponseEntity<T> result = null;
    Integer idProposeRequest = ((ProposeTransientTransfer) entity).getIdProposeRequest();
    if (idProposeRequest != null) {
      // It is a proposed change entity
      ProposeChangeEntity proposeChangeEntity = getOpenProposal(entity, entity.getId(), null);
      result = updateSaveEntity(entity, existingEntity);
      saveAccepted(proposeChangeEntity, entity);
    } else {
      // No proposal -> User has higher privileges or is owner of the entity
      result = updateSaveEntity(entity, existingEntity);
    }
    return result;
  }

  /**
   * Loads the request the entity refers to and makes sure that it is open and really concerns this entity.
   *
   * @param entity         The entity carrying the id of the request.
   * @param idEntity       The id of the entity to be changed, or null when the request creates an entity.
   * @param idParentEntity The id of the parent of a new entity, or null when the request changes an entity.
   * @return The open request.
   * @throws DataViolationException If there is no such open request.
   */
  private ProposeChangeEntity getOpenProposal(T entity, Integer idEntity, Integer idParentEntity) {
    return proposeChangeEntityJpaRepository.findById(((ProposeTransientTransfer) entity).getIdProposeRequest())
        .filter(proposal -> proposal.getEntity().equals(entity.getClass().getSimpleName())
            && Objects.equals(proposal.getIdEntity(), idEntity)
            && Objects.equals(proposal.getIdParentEntity(), idParentEntity)
            && proposal.getDataChangeState() == ProposeDataChangeState.OPEN)
        .orElseThrow(this::proposalNotDecidable);
  }

  private void saveAccepted(ProposeChangeEntity proposeChangeEntity, T entity) {
    proposeChangeEntity.setDataChangeState(ProposeDataChangeState.ACCEPTED);
    proposeChangeEntity.setNoteAcceptReject(((ProposeTransientTransfer) entity).getNoteRequestOrReject());
    proposeChangeEntityJpaRepository.save(proposeChangeEntity);
  }

  /**
   * A request can be decided on or change its recipient while the dialog of a user is still open. That is no attempt to
   * bypass the rights, so it must not count as a security breach.
   */
  private DataViolationException proposalNotDecidable() {
    return new DataViolationException("PROPOSE_CHANGE_ENTITY", "g.propose.change.not.decidable", new Object[0]);
  }

  /**
   * Runs the decision on a data change request in one transaction and reports a competing decision to the user.
   *
   * <p>
   * READ_COMMITTED lets the version of the request reveal the other decision. Under REPEATABLE READ MariaDB from 11.6
   * on ends the statement with the error 1020 instead.
   * </p>
   *
   * @param <R>      The type of the result.
   * @param decision Saves the decision and the entity concerned.
   * @return The result of the decision.
   * @throws Exception If the decision fails, in which case nothing is saved.
   */
  protected <R> R decideProposalInTransaction(Callable<R> decision) throws Exception {
    TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
    transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    try {
      return transactionTemplate.execute(_ -> {
        try {
          return decision.call();
        } catch (RuntimeException e) {
          throw e;
        } catch (Exception e) {
          throw new UndeclaredThrowableException(e);
        }
      });
    } catch (ConcurrencyFailureException e) {
      log.warn("Competing decision on a data change request: {}", e.getMessage());
      throw proposalNotDecidable();
    } catch (UndeclaredThrowableException e) {
      throw (Exception) e.getCause();
    }
  }

  /**
   * User can't change entity if another user created it -> create a proposal change
   *
   * @param entity         The entity with the proposed changes.
   * @param existingEntity The existing entity from the database.
   * @param parentEntity   The parent auditable entity.
   * @return ResponseEntity containing the existing entity (as proposal is created).
   */
  private ResponseEntity<T> createProposaleChangeResponse(T entity, T existingEntity, Auditable parentEntity)
      throws IllegalAccessException, InvocationTargetException, NoSuchMethodException {
    return ResponseEntity.ok().body(this.createProposaleChange(entity, existingEntity, parentEntity));
  }

  /**
   * Creates and saves a {@link ProposeChangeEntity} and its associated {@link ProposeChangeField}s based on the
   * differences between the proposed entity and the existing entity.
   *
   * @param entity         The entity with the proposed changes.
   * @param existingEntity The current state of the entity in the database.
   * @param parentEntity   The parent auditable entity, used to determine the owner of the original entity.
   * @return The existing entity, as no direct changes are made to it in this step.
   */
  protected T createProposaleChange(T entity, T existingEntity, Auditable parentEntity)
      throws IllegalAccessException, InvocationTargetException, NoSuchMethodException {
    proposeChangeService.proposeChange(entity, existingEntity, parentEntity,
        getUpdateCreateJpaRepository().getUpdatePropertyLevels(existingEntity),
        ((ProposeTransientTransfer) entity).getNoteRequestOrReject());
    return existingEntity;
  }

  /**
   * Override this too over rule the standard rights on writing entities without proposals change.
   *
   * @param user           The user attempting the edit.
   * @param newEntity      The entity with new values.
   * @param existingEntity The existing entity from the database.
   * @param parentEntity   The parent auditable entity.
   * @return {@code true} if the user has rights to edit, {@code false} otherwise.
   */
  protected boolean hasRightsForEditingEntity(User user, T newEntity, T existingEntity, Auditable parentEntity) {
    return UserAccessHelper.hasRightsForEditingOrDeleteOnEntity(user, (Auditable) existingEntity);
  }

  /**
   * Only for entities with a tenant id, that means private data. It checks that the entity has the right tenant or no
   * tenant set. For an existing entity it will be loaded, checked and returned.
   *
   * @param entity The entity to check and set the tenant for.
   * @param user   The currently authenticated user.
   * @return The existing entity if found and tenant matches, or the input entity if new.
   * @throws SecurityException If a security breach is detected (e.g., tenant mismatch).
   */
  protected T checkAndSetEntityWithTenant(T entity, final User user) {
    T existingEntity = null;

    if (((TenantBaseID) entity).getIdTenant() != null) {
      if (!user.getIdTenant().equals(((TenantBaseID) entity).getIdTenant())) {
        throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
      }
    }

    // Maybe the tenant is not set by the client, we set it always
    ((TenantBaseID) entity).setIdTenant(user.getIdTenant());

    if (entity.getId() != null) {
      existingEntity = getUpdateCreateJpaRepository().findById(entity.getId())
          .orElseThrow(() -> new ResourceNotFoundException(entity.getId()));
      if (!user.getIdTenant().equals(((TenantBaseID) existingEntity).getIdTenant())) {
        throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
      }
    } else {
      // New Entity with Tenant
      return entity;
    }
    return existingEntity;
  }

  /**
   * Certain entities have a relation with the user and not with the tenant. Therefore, this must be checked to ensure
   * that it is not misused. The user ID in the security context must match the user ID of the entity.
   *
   * @param entity The entity to check and set the user for.
   * @param user   The currently authenticated user.
   * @return The existing entity if found and user ID matches, or the input entity if new.
   * @throws SecurityException If a security breach is detected (e.g., user ID mismatch).
   */
  protected T checkAndSetEntityWithUser(T entity, final User user) {
    T existingEntity = null;

    checkAndSetUserBaseIDWithUser((UserBaseID) entity, user);

    if (entity.getId() != null) {
      existingEntity = getUpdateCreateJpaRepository().findById(entity.getId())
          .orElseThrow(() -> new ResourceNotFoundException(entity.getId()));
      if (!user.getIdUser().equals(((UserBaseID) existingEntity).getIdUser())) {
        throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
      }
    } else {
      // New Entity with Tenant
      return entity;
    }
    return existingEntity;
  }

  /**
   * Utility method to check and set the user ID on a {@link UserBaseID} entity. If the entity already has a user ID, it
   * verifies it against the provided user's ID. Otherwise, it sets the entity's user ID to the provided user's ID.
   *
   * @param entity The {@link UserBaseID} entity to check/modify.
   * @param user   The user whose ID should be set or checked against.
   * @throws SecurityException If the entity's user ID is already set and does not match the provided user's ID.
   */
  public static void checkAndSetUserBaseIDWithUser(UserBaseID entity, final User user) {
    if (entity.getIdUser() != null) {
      if (!user.getIdUser().equals(entity.getIdUser())) {
        throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
      }
    }
    // Maybe the user is not set by the client, we set it always
    entity.setIdUser(user.getIdUser());
  }

}
