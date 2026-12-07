package grafiosch.repository;

import java.time.LocalDateTime;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import grafiosch.entities.WebPushVapidKey;

/** The single VAPID key pair of the instance; written only by {@code WebPushVapidKeyService}. */
public interface WebPushVapidKeyJpaRepository extends JpaRepository<WebPushVapidKey, Integer> {

  /**
   * Inserts the key pair unless a concurrent first send inserted one already; the caller re-reads the row afterwards,
   * so both end with the same key.
   *
   * @param id         always {@link WebPushVapidKey#SINGLE_ID}
   * @param publicKey  uncompressed public point as base64url
   * @param privateKey encrypted private scalar
   * @param createdAt  time of generation, UTC
   * @return 1 when this call inserted the row, 0 when it existed
   */
  @Modifying
  @Query(value = """
      INSERT IGNORE INTO web_push_vapid_key (id_web_push_vapid_key, public_key, private_key, created_at)
      VALUES (?1, ?2, ?3, ?4)""", nativeQuery = true)
  int insertIgnore(Integer id, String publicKey, String privateKey, LocalDateTime createdAt);

  @Modifying
  @Query(value = "DELETE FROM web_push_vapid_key", nativeQuery = true)
  int deleteKey();
}
