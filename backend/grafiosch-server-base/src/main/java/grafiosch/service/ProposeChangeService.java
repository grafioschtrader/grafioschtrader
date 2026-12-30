package grafiosch.service;

import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.beanutils.PropertyUtils;
import org.apache.commons.lang3.SerializationUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.DataHelper;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertySelectiveUpdatableOrWhenNull;
import grafiosch.entities.Auditable;
import grafiosch.entities.BaseID;
import grafiosch.entities.ProposeChangeEntity;
import grafiosch.entities.ProposeChangeField;
import grafiosch.repository.ProposeChangeEntityJpaRepository;
import grafiosch.repository.ProposeChangeFieldJpaRepository;
import grafiosch.types.ProposeDataChangeState;

/**
 * Records data change requests of users who may not write a shared entity themselves. The dialogs and the uploads use it
 * alike, so that a request looks the same wherever it comes from.
 *
 * <p>
 * A request either changes an existing record or creates a new one. A new record has no id yet, therefore its request
 * names the parent record that carries the rights.
 * </p>
 */
@Service
public class ProposeChangeService {

  private static final Set<Class<? extends Annotation>> NEW_ENTITY_LEVELS = Set
      .of(PropertySelectiveUpdatableOrWhenNull.class, PropertyAlwaysUpdatable.class);

  private final ProposeChangeEntityJpaRepository proposeChangeEntityJpaRepository;
  private final ProposeChangeFieldJpaRepository proposeChangeFieldJpaRepository;

  public ProposeChangeService(ProposeChangeEntityJpaRepository proposeChangeEntityJpaRepository,
      ProposeChangeFieldJpaRepository proposeChangeFieldJpaRepository) {
    this.proposeChangeEntityJpaRepository = proposeChangeEntityJpaRepository;
    this.proposeChangeFieldJpaRepository = proposeChangeFieldJpaRepository;
  }

  /**
   * Records the request to change an existing entity.
   *
   * @param entity               the entity with the proposed values
   * @param existingEntity       the entity as it is stored
   * @param rightsEntity         the entity whose creator decides on the request
   * @param updatePropertyLevels annotations marking the properties a user may change
   * @param noteRequest          the reason given by the user, may be null
   * @return true if there was a difference and a request was saved
   */
  @Transactional
  public boolean proposeChange(BaseID<Integer> entity, BaseID<Integer> existingEntity, Auditable rightsEntity,
      Set<Class<? extends Annotation>> updatePropertyLevels, String noteRequest)
      throws IllegalAccessException, InvocationTargetException, NoSuchMethodException {
    List<ProposeChangeField> fields = DataHelper.getDiffPropertiesOfEntity(entity, existingEntity,
        updatePropertyLevels);
    if (fields.isEmpty()) {
      return false;
    }
    save(new ProposeChangeEntity(entity.getClass().getSimpleName(), entity.getId(), rightsEntity.getCreatedBy(),
        noteRequest), fields);
    return true;
  }

  /**
   * Records the request to create an entity below a parent the user may not write to.
   *
   * @param entity         the proposed entity without an id
   * @param rightsEntity   the parent whose creator decides on the request
   * @param parentProperty property of the entity holding the id of the parent
   * @param noteRequest    the reason given by the user, may be null
   */
  @Transactional
  public void proposeNewEntity(BaseID<Integer> entity, Auditable rightsEntity, String parentProperty,
      String noteRequest) throws ReflectiveOperationException {
    ProposeChangeEntity proposal = new ProposeChangeEntity(entity.getClass().getSimpleName(), null,
        rightsEntity.getCreatedBy(), noteRequest);
    proposal.setIdParentEntity(rightsEntity.getId());
    save(proposal, fieldsOfNewEntity(entity, parentProperty));
  }

  /**
   * Tells whether the user already has an open request with exactly the same values to change an entity.
   *
   * @param idUser               the user who would submit the request
   * @param entity               the entity with the proposed values
   * @param existingEntity       the entity as it is stored
   * @param updatePropertyLevels annotations marking the properties a user may change
   * @return true if another request would only repeat an open one
   */
  public boolean isChangeAlreadyProposed(Integer idUser, BaseID<Integer> entity, BaseID<Integer> existingEntity,
      Set<Class<? extends Annotation>> updatePropertyLevels)
      throws IllegalAccessException, InvocationTargetException, NoSuchMethodException {
    return hasSameFields(
        proposeChangeEntityJpaRepository.findByCreatedByAndEntityAndIdEntityAndDataChangeState(idUser,
            entity.getClass().getSimpleName(), entity.getId(), ProposeDataChangeState.OPEN.getValue()),
        DataHelper.getDiffPropertiesOfEntity(entity, existingEntity, updatePropertyLevels));
  }

  /**
   * Tells whether the user already has an open request with exactly the same values to create an entity.
   *
   * @param idUser         the user who would submit the request
   * @param entity         the proposed entity without an id
   * @param rightsEntity   the parent whose creator decides on the request
   * @param parentProperty property of the entity holding the id of the parent
   * @return true if another request would only repeat an open one
   */
  public boolean isNewEntityAlreadyProposed(Integer idUser, BaseID<Integer> entity, Auditable rightsEntity,
      String parentProperty) throws ReflectiveOperationException {
    return hasSameFields(
        proposeChangeEntityJpaRepository.findByCreatedByAndEntityAndIdParentEntityAndDataChangeState(idUser,
            entity.getClass().getSimpleName(), rightsEntity.getId(), ProposeDataChangeState.OPEN.getValue()),
        fieldsOfNewEntity(entity, parentProperty));
  }

  private List<ProposeChangeField> fieldsOfNewEntity(BaseID<Integer> entity, String parentProperty)
      throws ReflectiveOperationException {
    List<ProposeChangeField> fields = DataHelper.getDiffPropertiesOfEntity(entity,
        entity.getClass().getDeclaredConstructor().newInstance(), NEW_ENTITY_LEVELS);
    Integer idParent = (Integer) PropertyUtils.getProperty(entity, parentProperty);
    fields.add(new ProposeChangeField(parentProperty, SerializationUtils.serialize(idParent)));
    return fields;
  }

  private boolean hasSameFields(List<ProposeChangeEntity> proposals, List<ProposeChangeField> fields) {
    Map<String, byte[]> expected = valuesByField(fields);
    return proposals.stream().map(proposal -> valuesByField(proposal.getProposeChangeFieldList()))
        .anyMatch(actual -> actual.keySet().equals(expected.keySet())
            && actual.entrySet().stream().allMatch(e -> Arrays.equals(e.getValue(), expected.get(e.getKey()))));
  }

  private Map<String, byte[]> valuesByField(List<ProposeChangeField> fields) {
    return fields.stream().collect(Collectors.toMap(ProposeChangeField::getField, ProposeChangeField::getValue));
  }

  private void save(ProposeChangeEntity proposal, List<ProposeChangeField> fields) {
    Integer idProposeRequest = proposeChangeEntityJpaRepository.save(proposal).getIdProposeRequest();
    fields.forEach(field -> field.setIdProposeRequest(idProposeRequest));
    proposeChangeFieldJpaRepository.saveAll(fields);
  }
}
