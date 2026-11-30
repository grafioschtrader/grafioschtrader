package grafiosch.repository;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.GNetExchangeLog;

/**
 * Repository for managing GTNet exchange log entries. Provides methods for querying, aggregating, and deleting log
 * entries.
 */
public interface GNetExchangeLogJpaRepository
    extends JpaRepository<GNetExchangeLog, Integer>, GNetExchangeLogJpaRepositoryCustom {

  /**
   * Finds all log entries for a specific GTNet domain, ordered by timestamp descending.
   *
   * @param idGNet the GTNet identifier
   * @return list of log entries for the specified GTNet
   */
  List<GNetExchangeLog> findByIdGNetOrderByTimestampDesc(Integer idGNet);

  /**
   * Finds all log entries for a specific GTNet domain and entity kind, ordered by timestamp descending.
   *
   * @param idGNet     the GTNet identifier
   * @param entityKind the entity kind byte value
   * @return list of log entries for the specified GTNet and entity kind
   */
  @Query("SELECT g FROM GNetExchangeLog g WHERE g.idGNet = :idGNet AND g.entityKind = :entityKind "
      + "ORDER BY g.timestamp DESC")
  List<GNetExchangeLog> findByIdGNetAndEntityKindOrderByTimestampDesc(@Param("idGNet") Integer idGNet,
      @Param("entityKind") byte entityKind);

  /**
   * Finds log entries by period type that started before a specific date. Used by the aggregation job to find records
   * ready for roll-up.
   *
   * @param periodType the period type byte value
   * @param beforeDate the cutoff date
   * @return list of log entries matching the criteria
   */
  @Query("SELECT g FROM GNetExchangeLog g WHERE g.periodType = :periodType AND g.periodStart < :beforeDate "
      + "ORDER BY g.idGNet, g.entityKind, g.logAsSupplier, g.periodStart")
  List<GNetExchangeLog> findByPeriodTypeAndPeriodStartBefore(@Param("periodType") byte periodType,
      @Param("beforeDate") LocalDate beforeDate);

  /**
   * Deletes log entries by their IDs.
   *
   * @param ids list of log entry IDs to delete
   */
  @Transactional
  @Modifying
  @Query("DELETE FROM GNetExchangeLog g WHERE g.idGNetExchangeLog IN :ids")
  void deleteByIds(@Param("ids") List<Integer> ids);

  /**
   * Finds all log entries for a specific GTNet, entity kind, and role.
   *
   * @param idGNet        the GTNet identifier
   * @param entityKind    the entity kind byte value
   * @param logAsSupplier true for supplier role, false for consumer
   * @return list of matching log entries ordered by period start descending
   */
  @Query("SELECT g FROM GNetExchangeLog g WHERE g.idGNet = :idGNet AND g.entityKind = :entityKind "
      + "AND g.logAsSupplier = :logAsSupplier ORDER BY g.periodStart DESC, g.periodType ASC")
  List<GNetExchangeLog> findByIdGNetAndEntityKindAndRole(@Param("idGNet") Integer idGNet,
      @Param("entityKind") byte entityKind, @Param("logAsSupplier") boolean logAsSupplier);

  /**
   * Calculates aggregated success rates per GTNet supplier for consumer logs within a date range. Success rate =
   * SUM(entitiesUpdated) / SUM(entitiesSent). Only includes consumer logs (logAsSupplier = false).
   *
   * Named query: GNetExchangeLog.getSupplierSuccessRates Parameters: - entityKind - entity kind byte value - fromDate -
   * start of period (inclusive)
   *
   * @param entityKind the entity kind to filter by
   * @param fromDate   only include logs from this date onwards
   * @return list of Object[] where [0]=idGNet (Integer), [1]=successRate (Double)
   */
  @Query(nativeQuery = true, name = "GNetExchangeLog.getSupplierSuccessRates")
  List<Object[]> getSupplierSuccessRates(@Param("entityKind") byte entityKind, @Param("fromDate") LocalDate fromDate);
}
