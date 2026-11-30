package grafiosch.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.GNetMessage;
import grafiosch.rest.UpdateCreateJpaRepository;

public interface GNetMessageJpaRepository
    extends GNetMessageJpaRepositoryBase, GNetMessageJpaRepositoryCustom, UpdateCreateJpaRepository<GNetMessage> {

  /**
   * Marks a message as read by setting hasBeenRead to true, but only when its visibility is one the caller may see.
   * Without that predicate the flag of an {@code ADMIN_ONLY} message could be cleared through a bare id.
   *
   * @param idGNetMessage the ID of the message to mark as read
   * @param visibilities  the visibility values the caller may see, from {@code MessageVisibility.visibleTo(boolean)}
   * @return number of rows updated, 0 when the id does not exist or the caller may not see it
   */
  @Modifying
  @Query("UPDATE GNetMessage m SET m.hasBeenRead = true WHERE m.idGNetMessage = ?1 AND m.visibility IN ?2")
  int markAsRead(Integer idGNetMessage, List<Byte> visibilities);

  List<GNetMessage> findAllByOrderByIdGNetAscTimestampDesc();

  /**
   * Finds unanswered request messages based on direction and message codes.
   *
   * <p>
   * Outgoing (SEND) requests whose delivery permanently failed (delivery_status = 2 / FAILED) are excluded, because the
   * peer never received them and no reply can ever arrive. Incoming (RECEIVED) rows are returned regardless of
   * delivery_status — that column is not applicable to received messages.
   * </p>
   *
   * Named query: GNetMessage.findUnansweredRequests
   *
   * Returns Object[] with: [0] = id_g_net (Integer), [1] = id_g_net_message (Integer)
   *
   * @param sendRecv     the direction of request messages (0=SEND for outgoing, 1=RECEIVED for incoming)
   * @param messageCodes list of message codes that require a response (_RR_ codes: 1, 10, 50)
   * @return list of Object[] containing [id_g_net, id_g_net_message] for unanswered requests
   */
  @Query(name = "GNetMessage.findUnansweredRequests", nativeQuery = true)
  List<Object[]> findUnansweredRequests(byte sendRecv, List<Byte> messageCodes);

  /**
   * Finds messages by direction and message codes. Used for finding future-oriented broadcast messages.
   *
   * @param sendRecv     the message direction (0=SEND, 1=RECEIVED)
   * @param messageCodes list of message codes to search for
   * @return list of matching messages
   */
  @Query("SELECT m FROM GNetMessage m WHERE m.sendRecv = ?1 AND m.messageCode IN ?2")
  List<GNetMessage> findBySendRecvAndMessageCodeIn(byte sendRecv, List<Byte> messageCodes);

  /**
   * Finds an open GT_NET_OPERATION_DISCONTINUED_ALL_C message if one exists. An 'open' message is one that: - Was sent
   * by this instance (send_recv = 0) - Has message_code = 25 (GT_NET_OPERATION_DISCONTINUED_ALL_C) - Has closeStartDate
   * in the future - Has not been cancelled (no message with message_code = 27 and id_original_message pointing to it)
   *
   * Named query: GNetMessage.findOpenDiscontinuedMessage
   *
   * @param sendMessageCode  the SEND direction value (0)
   * @param discontinuedCode the GT_NET_OPERATION_DISCONTINUED_ALL_C value (25)
   * @param cancelCode       the GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C value (27)
   * @return the ID of the open discontinued message, or null if none exists
   */
  @Query(name = "GNetMessage.findOpenDiscontinuedMessage", nativeQuery = true)
  Integer findOpenDiscontinuedMessage(byte sendMessageCode, byte discontinuedCode, byte cancelCode);

  /**
   * Finds an open GT_NET_MAINTENANCE_ALL_C message if one exists. An 'open' message is one that: - Was sent by this
   * instance (send_recv = 0) - Has message_code = 24 (GT_NET_MAINTENANCE_ALL_C) - Has toDateTime in the future - Has
   * not been cancelled (no message with message_code = 26 and id_original_message pointing to it)
   *
   * Named query: GNetMessage.findOpenMaintenanceMessage
   *
   * @param sendMessageCode the SEND direction value (0)
   * @param maintenanceCode the GT_NET_MAINTENANCE_ALL_C value (24)
   * @param cancelCode      the GT_NET_MAINTENANCE_CANCEL_ALL_C value (26)
   * @return the ID of the open maintenance message, or null if none exists
   */
  @Query(name = "GNetMessage.findOpenMaintenanceMessage", nativeQuery = true)
  Integer findOpenMaintenanceMessage(byte sendMessageCode, byte maintenanceCode, byte cancelCode);

  /**
   * Returns the IDs of every maintenance announcement of this instance whose window has not ended yet and which was not
   * cancelled. Unlike {@code findOpenMaintenanceMessage} it does not stop at the first hit, because a peer may announce
   * several windows and a new one has to be checked against all of them for overlap.
   *
   * Named query: GNetMessage.findOpenMaintenanceMessages Parameters in SQL: - ?1 (sendMessageCode) - send_recv
   * discriminator, SendReceivedType.SEND for our own announcements - ?2 (maintenanceCode) - GT_NET_MAINTENANCE_ALL_C -
   * ?3 (cancelCode) - GT_NET_MAINTENANCE_CANCEL_ALL_C, used to exclude cancelled announcements
   *
   * @param sendMessageCode the send/received discriminator
   * @param maintenanceCode the maintenance announcement code
   * @param cancelCode      the maintenance cancellation code
   * @return the IDs of the still open announcements, empty when none is open
   */
  @Query(name = "GNetMessage.findOpenMaintenanceMessages", nativeQuery = true)
  List<Integer> findOpenMaintenanceMessages(byte sendMessageCode, byte maintenanceCode, byte cancelCode);

  /**
   * Counts messages grouped by idGNet for lazy loading support, restricted to the visibilities the caller may see, so
   * the badge count matches the rows the peer message endpoint will actually return. Returns list of Object[] where [0]
   * = idGNet (Integer), [1] = count (Long).
   *
   * @param visibilities the visibility values the caller may see
   * @return list of [idGNet, count] pairs
   */
  @Query("SELECT m.idGNet, COUNT(m) FROM GNetMessage m WHERE m.visibility IN ?1 GROUP BY m.idGNet")
  List<Object[]> countMessagesGroupedByIdGNet(List<Byte> visibilities);

  /**
   * Finds the messages of a GTNet domain that the caller may see, ordered by timestamp descending. Used for lazy
   * loading when a row is expanded in the UI. The visibility predicate is what keeps an {@code ADMIN_ONLY} thread out
   * of a non-administrator's view, because the endpoint itself is open to every authenticated user.
   *
   * @param idGNet       the GTNet domain ID
   * @param visibilities the visibility values the caller may see
   * @return list of messages ordered by timestamp descending (newest first)
   */
  List<GNetMessage> findByIdGNetAndVisibilityInOrderByTimestampDesc(Integer idGNet, List<Byte> visibilities);

  /**
   * Finds all messages that are replies to a given message. Used for cascade deletion of response messages when their
   * parent request is deleted.
   *
   * @param replyTo the ID of the parent message
   * @return list of response messages that reply to the specified message
   */
  List<GNetMessage> findByReplyTo(Integer replyTo);

  /** Finds the local copy of a received announcement by the message ID assigned by its sender. */
  Optional<GNetMessage> findByIdGNetAndSendRecvAndIdSourceGNetMessageAndMessageCode(Integer idGNet, byte sendRecv,
      Integer idSourceGNetMessage, byte messageCode);

  /** Finds the latest response that establishes a cooling-off period for a peer and request code. */
  @Query(name = "GNetMessage.findLatestCoolingOffResponse", nativeQuery = true)
  GNetMessage findLatestCoolingOffResponse(Integer idGNet, byte requestCode, byte received, byte sent);

  /**
   * Deletes reply messages that reference old GTNet messages being deleted. Must be called BEFORE
   * deleteOldMessagesByCodesAndDate to avoid FK constraint violations. Uses multi-table DELETE to cascade delete
   * associated parameters from g_net_message_param.
   *
   * Named query: GNetMessage.deleteRepliesToOldMessages
   *
   * @param messageCodes list of parent message codes whose replies should be deleted
   * @param beforeDate   delete replies to messages with timestamp before this date
   * @return number of affected rows (may be greater than deleted messages due to params)
   */
  @Transactional
  @Modifying
  @Query(nativeQuery = true)
  int deleteRepliesToOldMessages(List<Byte> messageCodes, LocalDateTime beforeDate);

  /**
   * Deletes old GTNet messages by message codes and timestamp threshold. Uses multi-table DELETE to cascade delete
   * associated parameters from g_net_message_param. IMPORTANT: Call deleteRepliesToOldMessages first to avoid FK
   * constraint violations on reply_to.
   *
   * Named query: GNetMessage.deleteOldMessagesByCodesAndDate
   *
   * @param messageCodes list of message codes to delete (e.g., 60, 61 for LastPrice, 80, 81 for HistoryPrice)
   * @param beforeDate   delete messages with timestamp before this date
   * @return number of affected rows (may be greater than deleted messages due to params)
   */
  @Transactional
  @Modifying
  @Query(nativeQuery = true)
  int deleteOldMessagesByCodesAndDate(List<Byte> messageCodes, LocalDateTime beforeDate);

  /**
   * Converts the count query result to a Map for efficient lookup.
   *
   * @param visibilities the visibility values the caller may see
   * @return Map with idGNet as key and message count as value
   */
  default Map<Integer, Integer> countMessagesByIdGNet(List<Byte> visibilities) {
    return countMessagesGroupedByIdGNet(visibilities).stream()
        .collect(Collectors.toMap(row -> (Integer) row[0], row -> ((Long) row[1]).intValue()));
  }

  /**
   * Finds all admin messages (messageCode=30) with specific visibility, ordered by idGNet and timestamp. Used for the
   * admin messages tab to display messages filtered by visibility level.
   *
   * @param messageCode the message code (30 = GT_NET_ADMIN_MESSAGE_SEL_C)
   * @param visibility  the visibility level (0 = ALL_USERS, 1 = ADMIN_ONLY)
   * @return list of admin messages with the specified visibility, ordered by idGNet ASC, timestamp DESC
   */
  @Query("SELECT m FROM GNetMessage m WHERE m.messageCode = ?1 AND m.visibility = ?2 ORDER BY m.idGNet ASC, m.timestamp DESC")
  List<GNetMessage> findAdminMessagesByCodeAndVisibility(byte messageCode, byte visibility);

  /**
   * Convenience method to find admin messages (messageCode=30) with specific visibility.
   *
   * @param visibility the visibility level (0 = ALL_USERS, 1 = ADMIN_ONLY)
   * @return list of admin messages with the specified visibility
   */
  default List<GNetMessage> findAdminMessagesByVisibility(byte visibility) {
    return findAdminMessagesByCodeAndVisibility(
        grafiosch.gnet.GNetCoreMessageCode.GT_NET_ADMIN_MESSAGE_SEL_C.getValue(), visibility);
  }

  /**
   * Finds all admin messages (messageCode=30) for administrators (both ALL_USERS and ADMIN_ONLY visibility). Used for
   * the admin messages tab when an admin user is viewing.
   *
   * @param messageCode         the message code (30 = GT_NET_ADMIN_MESSAGE_SEL_C)
   * @param allUsersVisibility  the ALL_USERS visibility value (0)
   * @param adminOnlyVisibility the ADMIN_ONLY visibility value (1)
   * @return list of admin messages with either visibility, ordered by idGNet ASC, timestamp DESC
   */
  @Query("SELECT m FROM GNetMessage m WHERE m.messageCode = ?1 AND m.visibility IN (?2, ?3) ORDER BY m.idGNet ASC, m.timestamp DESC")
  List<GNetMessage> findAdminMessagesForAdmin(byte messageCode, byte allUsersVisibility, byte adminOnlyVisibility);

  /**
   * Convenience method to find all admin messages (messageCode=30) for administrators using enum values.
   *
   * @return list of admin messages with ALL_USERS or ADMIN_ONLY visibility, ordered by idGNet ASC, timestamp DESC
   */
  default List<GNetMessage> findAdminMessagesForAdmin() {
    return findAdminMessagesForAdmin(grafiosch.gnet.GNetCoreMessageCode.GT_NET_ADMIN_MESSAGE_SEL_C.getValue(),
        grafiosch.gnet.MessageVisibility.ALL_USERS.getValue(), grafiosch.gnet.MessageVisibility.ADMIN_ONLY.getValue());
  }

  /**
   * Counts admin messages (messageCode=30) grouped by idGNet for a specific visibility level. Used for badge counts in
   * the admin messages tab. Returns list of Object[] where [0] = idGNet (Integer), [1] = count (Long).
   *
   * @param messageCode the message code (30 = GT_NET_ADMIN_MESSAGE_SEL_C)
   * @param visibility  the visibility level (0 = ALL_USERS, 1 = ADMIN_ONLY)
   * @return list of [idGNet, count] pairs for admin messages with the specified visibility
   */
  @Query("SELECT m.idGNet, COUNT(m) FROM GNetMessage m WHERE m.messageCode = ?1 AND m.visibility = ?2 GROUP BY m.idGNet")
  List<Object[]> countAdminMessagesGroupedByIdGNetAndVisibility(byte messageCode, byte visibility);

  /**
   * Converts the visibility-filtered count query result to a Map for efficient lookup.
   *
   * @param visibility the visibility level (0 = ALL_USERS, 1 = ADMIN_ONLY)
   * @return Map with idGNet as key and message count as value
   */
  default Map<Integer, Integer> countAdminMessagesByVisibility(byte visibility) {
    return countAdminMessagesGroupedByIdGNetAndVisibility(
        grafiosch.gnet.GNetCoreMessageCode.GT_NET_ADMIN_MESSAGE_SEL_C.getValue(), visibility).stream()
            .collect(Collectors.toMap(row -> (Integer) row[0], row -> ((Long) row[1]).intValue()));
  }

  /**
   * Counts admin messages (messageCode=30) grouped by idGNet for administrators (both ALL_USERS and ADMIN_ONLY
   * visibility). Returns list of Object[] where [0] = idGNet (Integer), [1] = count (Long).
   *
   * @param messageCode         the message code (30 = GT_NET_ADMIN_MESSAGE_SEL_C)
   * @param allUsersVisibility  the ALL_USERS visibility value (0)
   * @param adminOnlyVisibility the ADMIN_ONLY visibility value (1)
   * @return list of [idGNet, count] pairs for admin messages with either visibility
   */
  @Query("SELECT m.idGNet, COUNT(m) FROM GNetMessage m WHERE m.messageCode = ?1 AND m.visibility IN (?2, ?3) GROUP BY m.idGNet")
  List<Object[]> countAdminMessagesGroupedByIdGNetForAdmin(byte messageCode, byte allUsersVisibility,
      byte adminOnlyVisibility);

  /**
   * Convenience method to count admin messages (messageCode=30) for administrators using enum values.
   *
   * @return Map with idGNet as key and message count as value
   */
  default Map<Integer, Integer> countAdminMessagesForAdmin() {
    return countAdminMessagesGroupedByIdGNetForAdmin(
        grafiosch.gnet.GNetCoreMessageCode.GT_NET_ADMIN_MESSAGE_SEL_C.getValue(),
        grafiosch.gnet.MessageVisibility.ALL_USERS.getValue(), grafiosch.gnet.MessageVisibility.ADMIN_ONLY.getValue())
            .stream().collect(Collectors.toMap(row -> (Integer) row[0], row -> ((Long) row[1]).intValue()));
  }

  /**
   * Finds a message by its ID. Used for visibility enforcement when saving replies.
   *
   * @param idGNetMessage the message ID
   * @return the message, or null if not found
   */
  GNetMessage findByIdGNetMessage(Integer idGNetMessage);
}
