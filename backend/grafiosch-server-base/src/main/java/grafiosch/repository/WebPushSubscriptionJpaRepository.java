package grafiosch.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.WebPushSubscription;

/**
 * The push subscriptions of the devices. Every access on behalf of a user is restricted by {@code id_user}; the
 * updates after a send are conditional on the endpoint hash, so a late answer never touches a row that another
 * activation took over meanwhile.
 */
public interface WebPushSubscriptionJpaRepository
    extends JpaRepository<WebPushSubscription, Integer>, WebPushSubscriptionJpaRepositoryCustom {

  List<WebPushSubscription> findByIdUserOrderByCreatedAt(Integer idUser);

  Optional<WebPushSubscription> findByEndpointHash(String endpointHash);

  Optional<WebPushSubscription> findByIdWebPushSubscriptionAndIdUser(Integer idWebPushSubscription, Integer idUser);

  int countByIdUser(Integer idUser);

  @Query("SELECT s.deviceName FROM WebPushSubscription s WHERE s.idUser = ?1 ORDER BY s.deviceName")
  List<String> findDeviceNamesByIdUser(Integer idUser);

  @Query("SELECT s.idWebPushSubscription FROM WebPushSubscription s WHERE s.idUser = ?1")
  List<Integer> findIdsByIdUser(Integer idUser);

  /** Refreshes the confirmation time of a row after a sign-in; name and content choice stay. */
  @Transactional
  @Modifying
  @Query("UPDATE WebPushSubscription s SET s.lastSeenAt = ?2 WHERE s.idWebPushSubscription = ?1")
  int touchLastSeen(Integer idWebPushSubscription, LocalDateTime now);

  /** Records an acceptance by the push service; 0 when the row was deleted or taken over meanwhile. */
  @Transactional
  @Modifying
  @Query("""
      UPDATE WebPushSubscription s SET s.lastSuccessAt = ?3, s.failureCount = 0
      WHERE s.idWebPushSubscription = ?1 AND s.endpointHash = ?2""")
  int recordSuccess(Integer idWebPushSubscription, String endpointHash, LocalDateTime now);

  /** Records a failed send; 0 when the row was deleted or taken over meanwhile. */
  @Transactional
  @Modifying
  @Query("""
      UPDATE WebPushSubscription s SET s.lastFailureAt = ?3, s.lastFailureStatus = ?4,
      s.failureCount = CASE WHEN s.failureCount < 32767 THEN s.failureCount + 1 ELSE s.failureCount END
      WHERE s.idWebPushSubscription = ?1 AND s.endpointHash = ?2""")
  int recordFailure(Integer idWebPushSubscription, String endpointHash, LocalDateTime now, Short status);

  /** Deletes a subscription the push service no longer knows; 0 when it was taken over meanwhile. */
  @Transactional
  @Modifying
  @Query("DELETE FROM WebPushSubscription s WHERE s.idWebPushSubscription = ?1 AND s.endpointHash = ?2")
  int deleteGone(Integer idWebPushSubscription, String endpointHash);

  /** Deletes a device of the user; 0 when it is not the user's. */
  @Modifying
  @Query("DELETE FROM WebPushSubscription s WHERE s.idWebPushSubscription = ?1 AND s.idUser = ?2")
  int deleteOwn(Integer idWebPushSubscription, Integer idUser);

  /** Deletes every device of a user, after a password reset by mail. */
  @Modifying
  @Query("DELETE FROM WebPushSubscription s WHERE s.idUser = ?1")
  int deleteByIdUser(Integer idUser);

  /**
   * Selects the recipients of a push sent to every user, such as an administrator announcement: the enabled users
   * whose effective push flag for the message type is true and who have at least one device. Each user appears once.
   *
   * Named query: WebPushSubscription.findPushRecipientsForMessageType
   *
   * @param messageComType value of the message type, matched against {@code mail_setting_forward.message_com_type}
   * @param pushDefault    the push flag in effect for a user without a stored value, 1 or 0
   * @return rows of {@code id_user} and {@code locale}
   */
  @Query(nativeQuery = true)
  List<Object[]> findPushRecipientsForMessageType(byte messageComType, int pushDefault);

  /** Deletes every subscription of the instance, with the rotation of the key pair they are bound to. */
  @Modifying
  @Query(value = "DELETE FROM web_push_subscription", nativeQuery = true)
  int deleteAllSubscriptions();
}
