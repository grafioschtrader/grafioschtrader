package grafiosch.repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import grafiosch.entities.GNetMessageAttempt;
import grafiosch.gnet.model.GNetMessageAttemptView;
import jakarta.transaction.Transactional;

/**
 * Repository for managing GNetMessageAttempt entities that track per-target delivery status for future-oriented
 * broadcast messages.
 *
 * <p>
 * This repository provides methods for:
 * </p>
 * <ul>
 * <li>Finding pending deliveries (hasSend = false) by message or target</li>
 * <li>Finding and deleting specific message-target combinations</li>
 * <li>Querying pending future-oriented messages for the delivery task</li>
 * </ul>
 *
 * @see GNetMessageAttempt
 */
public interface GNetMessageAttemptJpaRepository extends JpaRepository<GNetMessageAttempt, Integer> {

  /**
   * Finds all pending delivery attempts for a specific message. Used when sending a message to check which targets
   * still need delivery.
   *
   * @param idGNetMessage the message ID
   * @return list of attempts where hasSend = false
   */
  List<GNetMessageAttempt> findByIdGNetMessageAndHasSendFalse(Integer idGNetMessage);

  /**
   * Finds all pending delivery attempts targeting a specific remote. Used after handshake to prioritize deliveries to
   * newly connected partners.
   *
   * @param idGNet the target GTNet ID
   * @return list of pending attempts for this target
   */
  List<GNetMessageAttempt> findByIdGNetAndHasSendFalse(Integer idGNet);

  /**
   * Finds all delivery attempts for a specific message (both pending and completed). Used for checking delivery status
   * and cancellation processing.
   *
   * @param idGNetMessage the message ID
   * @return list of all attempts for this message
   */
  List<GNetMessageAttempt> findByIdGNetMessage(Integer idGNetMessage);

  /**
   * Finds a specific message-target delivery attempt. Used to check if an attempt already exists before creating a new
   * one.
   *
   * @param idGNetMessage the message ID
   * @param idGNet        the target GTNet ID
   * @return optional containing the attempt if found
   */
  Optional<GNetMessageAttempt> findByIdGNetMessageAndIdGNet(Integer idGNetMessage, Integer idGNet);

  /**
   * Deletes all delivery attempts for a specific message-target combination. Used when processing cancellations to
   * remove pending original message deliveries.
   *
   * @param idGNetMessage the message ID
   * @param idGNet        the target GTNet ID
   */
  @Modifying
  @Transactional
  void deleteByIdGNetMessageAndIdGNet(Integer idGNetMessage, Integer idGNet);

  /**
   * Deletes all delivery attempts for a specific message. Used when cleaning up after a message's effective dates have
   * passed.
   *
   * @param idGNetMessage the message ID
   */
  @Modifying
  @Transactional
  void deleteByIdGNetMessage(Integer idGNetMessage);

  /**
   * Finds all pending delivery attempts for future-oriented message types. Used by GNetFutureMessageDeliveryTask to
   * find messages that need delivery.
   *
   * Named query: GNetMessageAttempt.findPendingFutureMessages Parameters in SQL: - ?1 (messageCodes): List of byte
   * values for future-oriented message codes (24, 25, 26, 27)
   *
   * @param messageCodes list of message code bytes to filter by
   * @return list of pending attempts for future-oriented messages
   */
  @Query(nativeQuery = true)
  List<GNetMessageAttempt> findPendingFutureMessages(List<Byte> messageCodes);

  /** Returns administrator-facing attempt rows for messages stored under one GTNet entry. */
  @Query("""
      SELECT a.idGNetMessageAttempt, a.idGNetMessage, m.messageCode, m.timestamp, a.idGNet,
             target.domainRemoteName, a.attemptStatus, a.tryCount, a.lastAttemptTimestamp, a.sendTimestamp, a.lastError
        FROM GNetMessageAttempt a
        JOIN GNetMessage m ON m.idGNetMessage = a.idGNetMessage
        JOIN GNet target ON target.idGNet = a.idGNet
       WHERE m.idGNet = ?1
       ORDER BY m.timestamp DESC, target.domainRemoteName ASC
      """)
  List<Object[]> findViewRowsBySourceIdGNet(Integer idGNet);

  /** Counts attempts by the GTNet entry under which their source message is stored. */
  @Query("""
      SELECT m.idGNet, COUNT(a)
        FROM GNetMessageAttempt a
        JOIN GNetMessage m ON m.idGNetMessage = a.idGNetMessage
       GROUP BY m.idGNet
      """)
  List<Object[]> countGroupedBySourceIdGNet();

  default List<GNetMessageAttemptView> findViewsBySourceIdGNet(Integer idGNet) {
    return findViewRowsBySourceIdGNet(idGNet).stream()
        .map(row -> new GNetMessageAttemptView((Integer) row[0], (Integer) row[1], ((Number) row[2]).byteValue(),
            (java.time.LocalDateTime) row[3], (Integer) row[4], (String) row[5], ((Number) row[6]).byteValue(),
            ((Number) row[7]).intValue(), (java.time.LocalDateTime) row[8], (java.time.LocalDateTime) row[9],
            (String) row[10]))
        .toList();
  }

  default Map<Integer, Integer> countBySourceIdGNet() {
    return countGroupedBySourceIdGNet().stream()
        .collect(Collectors.toMap(row -> (Integer) row[0], row -> ((Number) row[1]).intValue()));
  }

  /**
   * Checks if any pending delivery attempts exist for a specific message. Used to quickly determine if a message has
   * outstanding deliveries.
   *
   * @param idGNetMessage the message ID
   * @return true if any pending attempts exist
   */
  boolean existsByIdGNetMessageAndHasSendFalse(Integer idGNetMessage);

  /**
   * Counts pending delivery attempts for a specific message. Used for progress tracking and logging.
   *
   * @param idGNetMessage the message ID
   * @return count of pending attempts
   */
  long countByIdGNetMessageAndHasSendFalse(Integer idGNetMessage);

}
