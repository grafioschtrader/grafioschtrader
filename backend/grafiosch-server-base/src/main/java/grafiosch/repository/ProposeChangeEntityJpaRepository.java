package grafiosch.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import grafiosch.common.UpdateQuery;
import grafiosch.entities.ProposeChangeEntity;
import grafiosch.rest.UpdateCreateJpaRepository;

public interface ProposeChangeEntityJpaRepository extends JpaRepository<ProposeChangeEntity, Integer>,
    ProposeChangeEntityJpaRepositoryCustom, UpdateCreateJpaRepository<ProposeChangeEntity> {

  List<ProposeChangeEntity> findByCreatedBy(Integer createdBy);

  List<ProposeChangeEntity> findByDataChangeState(byte dateChangeState);

  List<ProposeChangeEntity> findByIdOwnerEntityAndDataChangeState(Integer idOwnerEntity, byte dateChangeState);

  List<ProposeChangeEntity> findByCreatedByAndEntityAndIdEntityAndDataChangeState(Integer createdBy, String entity,
      Integer idEntity, byte dataChangeState);

  List<ProposeChangeEntity> findByCreatedByAndEntityAndIdParentEntityAndDataChangeState(Integer createdBy,
      String entity, Integer idParentEntity, byte dataChangeState);

  /**
   * Hands the open requests for the shared data of one user over to another user. Must accompany every transfer of
   * shared data, because the recipient of a request sees it and may refuse it.
   *
   * @param fromIdUser the user who gives up the shared data
   * @param toIdUser   the user who gets the shared data
   */
  @UpdateQuery(value = """
      UPDATE propose_change_entity pe JOIN propose_request pr ON pr.id_propose_request = pe.id_propose_request
      SET pe.id_owner_entity = ?2 WHERE pe.id_owner_entity = ?1 AND pr.data_change_state = 0""", nativeQuery = true)
  void moveOpenToOtherOwner(Integer fromIdUser, Integer toIdUser);

  /**
   * Deletes the open requests to create records below a parent, which are pointless once the parent is gone. The
   * dependent rows follow through their foreign keys.
   *
   * @param entity         simple class name of the entity the requests would create
   * @param idParentEntity id of the deleted parent
   */
  @UpdateQuery(value = """
      DELETE pr FROM propose_request pr JOIN propose_change_entity pe ON pe.id_propose_request = pr.id_propose_request
      WHERE pr.entity = ?1 AND pe.id_parent_entity = ?2 AND pr.data_change_state = 0""", nativeQuery = true)
  void deleteOpenByEntityAndIdParentEntity(String entity, Integer idParentEntity);

  /**
   * Usage of this delete statement because of cascade delete in database and only unidirectional mapping
   */
  @Override
  @UpdateQuery(value = "DELETE FROM propose_request WHERE id_propose_request = ?1", nativeQuery = true)
  void deleteById(Integer id);

}
