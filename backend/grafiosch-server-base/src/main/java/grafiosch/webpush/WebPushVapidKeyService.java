package grafiosch.webpush;

import java.security.KeyPair;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jasypt.exceptions.EncryptionOperationNotPossibleException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.WebPushVapidKey;
import grafiosch.repository.WebPushSubscriptionJpaRepository;
import grafiosch.repository.WebPushVapidKeyJpaRepository;

/**
 * Owns the VAPID key pair of the instance. It is generated on first need inside a transaction that inserts with
 * {@code INSERT IGNORE} and re-reads, so two concurrent first sends end with one key.
 *
 * <p>
 * When the private key cannot be decrypted, typically after a wrong {@code JASYPT_ENCRYPTOR_PASSWORD}, push pauses: no
 * key is served, one error is logged per start, and neither the key nor any subscription is touched. Once the password
 * is corrected, the same key works again. Only {@link #rotate()}, an explicit administrator action, replaces the key.
 * </p>
 */
@Service
public class WebPushVapidKeyService {
  private static final Logger log = LoggerFactory.getLogger(WebPushVapidKeyService.class);

  private final WebPushVapidKeyJpaRepository keyRepository;
  private final WebPushSubscriptionJpaRepository subscriptions;
  private final VapidJwt vapidJwt;
  private final TransactionTemplate transaction;
  private final AtomicBoolean decryptionFailureLogged = new AtomicBoolean();
  private volatile VapidKeys cached;

  public WebPushVapidKeyService(WebPushVapidKeyJpaRepository keyRepository,
      WebPushSubscriptionJpaRepository subscriptions, VapidJwt vapidJwt, PlatformTransactionManager manager) {
    this.keyRepository = keyRepository;
    this.subscriptions = subscriptions;
    this.vapidJwt = vapidJwt;
    this.transaction = new TransactionTemplate(manager);
    this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    // The re-read after an ignored insert must see the row a concurrent first send committed
    this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
  }

  /**
   * The usable key pair, generated when none exists.
   *
   * @return the key pair, or empty when the stored private key cannot be decrypted
   */
  public Optional<VapidKeys> keys() {
    VapidKeys keys = cached;
    if (keys != null) {
      return Optional.of(keys);
    }
    WebPushVapidKey row = transaction.execute(_ -> keyRepository.findById(WebPushVapidKey.SINGLE_ID)
        .orElseGet(this::generateAndReread));
    try {
      ECPrivateKey privateKey = P256.decodeScalar(P256.fromBase64Url(row.decryptPrivateKey()));
      keys = new VapidKeys(row.getPublicKey(), privateKey);
      cached = keys;
      return Optional.of(keys);
    } catch (EncryptionOperationNotPossibleException e) {
      if (decryptionFailureLogged.compareAndSet(false, true)) {
        log.error("The VAPID private key cannot be decrypted; Web Push is paused until JASYPT_ENCRYPTOR_PASSWORD "
            + "is corrected or the key is rotated by an administrator");
      }
      return Optional.empty();
    }
  }

  private WebPushVapidKey generateAndReread() {
    KeyPair pair = P256.generate();
    String publicKey = P256.base64Url(P256.encodePoint((ECPublicKey) pair.getPublic()));
    String privateKey = WebPushVapidKey
        .encryptPrivateKey(P256.base64Url(P256.encodeScalar((ECPrivateKey) pair.getPrivate())));
    if (keyRepository.insertIgnore(WebPushVapidKey.SINGLE_ID, publicKey, privateKey,
        LocalDateTime.now(ZoneOffset.UTC)) == 1) {
      log.info("Generated the VAPID key pair of this instance");
    }
    keyRepository.flush();
    return keyRepository.findById(WebPushVapidKey.SINGLE_ID).orElseThrow();
  }

  /**
   * Deletes the key pair and every subscription in one transaction and clears the token cache. Every device has to be
   * activated again; the next need generates a new pair. This is the way out when the encryption password is lost.
   */
  public void rotate() {
    transaction.executeWithoutResult(_ -> {
      subscriptions.deleteAllSubscriptions();
      keyRepository.deleteKey();
    });
    cached = null;
    decryptionFailureLogged.set(false);
    vapidJwt.clear();
    log.info("Rotated the VAPID key pair; all push subscriptions were deleted");
  }
}
