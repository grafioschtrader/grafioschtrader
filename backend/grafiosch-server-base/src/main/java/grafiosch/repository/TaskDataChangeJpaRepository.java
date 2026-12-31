package grafiosch.repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import grafiosch.entities.TaskDataChange;
import grafiosch.rest.UpdateCreateJpaRepository;
import jakarta.transaction.Transactional;

public interface TaskDataChangeJpaRepository extends JpaRepository<TaskDataChange, Integer>,
    TaskDataChangeJpaRepositoryCustom, UpdateCreateJpaRepository<TaskDataChange> {

  /**
   * Finds all task data changes where the idTask is in the provided list. Used for filtering tasks by selected task
   * types.
   *
   * @param idTasks list of task type IDs to filter by
   * @return list of matching TaskDataChange entities
   */
  List<TaskDataChange> findByIdTaskIn(List<Byte> idTasks);

  Optional<TaskDataChange> findTopByProgressStateTypeAndEarliestStartTimeLessThanEqualOrderByExecutionPriorityAscCreationTimeAsc(
      byte progressState, LocalDateTime earliestStartTime);

  /**
   * The next tasks a worker of a queue may start: in the given state, due, of one of the task types of the queue and
   * not already taken by another worker of the same queue, by priority and then by creation time.
   *
   * @param progressState the state, normally waiting
   * @param now           tasks whose earliest start time is not after this are due
   * @param idTasks       the task type values of the queue; must not be empty
   * @param claimed       the tasks other workers of the queue hold; must not be empty, pass a non-existing ID
   * @param pageable      normally the first entry only
   * @return the candidates in order
   */
  @Query("""
      SELECT t FROM TaskDataChange t WHERE t.progressStateType = ?1 AND t.earliestStartTime <= ?2 AND t.idTask IN ?3
      AND t.idTaskDataChange NOT IN ?4 ORDER BY t.executionPriority ASC, t.creationTime ASC""")
  List<TaskDataChange> findNextInQueue(byte progressState, LocalDateTime now, List<Byte> idTasks, List<Integer> claimed,
      Pageable pageable);

  Optional<TaskDataChange> findByIdTaskAndIdEntityAndProgressStateType(byte idTask, Integer idEntity,
      byte progressStateType);

  /**
   * Whether a task of the given type for the given entity is in the given state. Unlike
   * {@link #findByIdTaskAndIdEntityAndProgressStateType(byte, Integer, byte)} it does not fail when several such tasks
   * exist, which concurrent enqueuing can produce. A null {@code idEntity} matches the tasks without an entity.
   *
   * @param idTask            the task type value
   * @param idEntity          the entity the task is for, or null for the tasks without an entity
   * @param progressStateType the progress state, normally waiting
   * @return true when at least one such task exists
   */
  boolean existsByIdTaskAndIdEntityAndProgressStateType(byte idTask, Integer idEntity, byte progressStateType);

  /**
   * Like {@link #existsByIdTaskAndIdEntityAndProgressStateType(byte, Integer, byte)}, but also compares the entity
   * name, for a task type whose entity ID may refer to different entities. Null values match tasks without them.
   *
   * @param idTask            the task type value
   * @param entity            the simple class name of the entity, or null for the tasks without an entity
   * @param idEntity          the entity the task is for, or null for the tasks without an entity
   * @param progressStateType the progress state, normally waiting
   * @return true when at least one such task exists
   */
  boolean existsByIdTaskAndEntityAndIdEntityAndProgressStateType(byte idTask, String entity, Integer idEntity,
      byte progressStateType);

  /**
   * Whether a task without an entity ID is in the given state, told apart by the additional information of the task. A
   * task type that runs in different modes without an entity uses it to find only the tasks of the wanted mode.
   *
   * @param idTask            the task type value
   * @param oldValueString    the additional information, or null for the tasks without any
   * @param progressStateType the progress state, normally waiting
   * @return true when at least one such task exists
   */
  boolean existsByIdTaskAndIdEntityIsNullAndOldValueStringAndProgressStateType(byte idTask, String oldValueString,
      byte progressStateType);

  /**
   * The latest task of a type for each of the given entities. A task that is enqueued on request tells the state of its
   * entity this way, without a state of its own there.
   *
   * @param idTask     the task type value
   * @param entity     the simple class name of the entity
   * @param idEntities the entities, must not be empty
   * @return one task per entity that has any
   */
  @Query("""
      SELECT t FROM TaskDataChange t WHERE t.idTaskDataChange IN (SELECT MAX(l.idTaskDataChange)
      FROM TaskDataChange l WHERE l.idTask = ?1 AND l.entity = ?2 AND l.idEntity IN ?3 GROUP BY l.idEntity)""")
  List<TaskDataChange> findLatestPerEntity(byte idTask, String entity, Collection<Integer> idEntities);

  @Transactional
  void removeByIdTaskDataChangeAndProgressStateTypeNot(Integer idTaskDataChange, byte progressStateType);

  @Transactional
  void removeByIdTaskAndProgressStateType(byte idTask, byte progressStateType);

  /**
   * Removes the tasks of one entity in the given state, for example the waiting ones when the entity is deleted.
   *
   * @param idEntity          the ID of the entity
   * @param entity            the simple class name of the entity
   * @param progressStateType the state of the tasks to remove
   */
  @Transactional
  void removeByIdEntityAndEntityAndProgressStateType(Integer idEntity, String entity, byte progressStateType);

  /** Deletes all tasks in exactly the given state, across task types and queues. */
  @Modifying
  @Transactional
  @Query("DELETE FROM TaskDataChange t WHERE t.progressStateType = ?1")
  int deleteByProgressState(byte progressStateType);

  boolean existsByIdTaskAndProgressStateType(byte idTask, byte progressStateType);

  /**
   * Returns the latest earliest start time among the tasks of one type that are in the given state and target no
   * entity. A scheduler uses it to place work that depends on such a task behind it.
   *
   * @param idTask            the task type
   * @param progressStateType the progress state, usually waiting
   * @return the latest earliest start time, or null when there is no such task
   */
  @Query("""
      SELECT MAX(t.earliestStartTime) FROM TaskDataChange t
      WHERE t.idTask = ?1 AND t.idEntity IS NULL AND t.progressStateType = ?2""")
  LocalDateTime findLatestEarliestStartOfUntargeted(byte idTask, byte progressStateType);

  /**
   * The tasks of a type for an entity that are in the given state.
   *
   * @param idTask            the task type value
   * @param idEntity          the entity the task is for
   * @param progressStateType the progress state
   * @return the ids of the tasks, the oldest first
   */
  @Query("""
      SELECT t.idTaskDataChange FROM TaskDataChange t
      WHERE t.idTask = :idTask AND t.idEntity = :idEntity AND t.progressStateType = :progressStateType
      ORDER BY t.idTaskDataChange""")
  List<Integer> findIdsByTaskAndEntityAndState(byte idTask, Integer idEntity, byte progressStateType);

  /**
   * Moves the start of a task that is in the given state. The condition is part of the update, so a task that started
   * in the meantime is not changed and the caller learns it from the result. The row is addressed by its key, because
   * the table has no other index and a search in the update would wait for the tasks of others.
   *
   * @param idTaskDataChange  the task
   * @param progressStateType the progress state, normally waiting
   * @param start             the new earliest start time
   * @return 1, or 0 when the task was no longer in this state
   */
  @Modifying(flushAutomatically = true)
  @Transactional
  @Query("""
      UPDATE TaskDataChange t SET t.earliestStartTime = :start
      WHERE t.idTaskDataChange = :idTaskDataChange AND t.progressStateType = :progressStateType""")
  int postpone(Integer idTaskDataChange, byte progressStateType, LocalDateTime start);

  long removeByExecEndTimeBefore(LocalDateTime dateTime);

  @Modifying
  @Transactional
  @Query("UPDATE TaskDataChange t SET t.progressStateType = ?2 WHERE t.progressStateType = ?1")
  int changeFromToProgressState(byte fromState, byte toState);

}
