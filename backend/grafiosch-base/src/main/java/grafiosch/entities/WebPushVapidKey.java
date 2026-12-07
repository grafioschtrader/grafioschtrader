package grafiosch.entities;

import java.time.LocalDateTime;

import org.jasypt.encryption.StringEncryptor;

import com.fasterxml.jackson.annotation.JsonIgnore;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The VAPID key pair (RFC 8292) of this instance, with which every Web Push request is signed. There is exactly one row,
 * created on first need. Every push subscription of a browser is bound to the public key it was created with, so
 * replacing the pair makes every registered device inactive.
 *
 * <p>
 * The private scalar is encrypted with {@link ConnectorApiKey#stringEncryptor()}, keyed by
 * {@code JASYPT_ENCRYPTOR_PASSWORD}. The entity is never sent over REST and never exported; only the public key leaves
 * the server.
 * </p>
 */
@Entity
@Table(name = WebPushVapidKey.TABNAME)
public class WebPushVapidKey {
  public static final String TABNAME = "web_push_vapid_key";
  /** The id of the only row. */
  public static final int SINGLE_ID = 1;

  private static final StringEncryptor ENCRYPTOR = ConnectorApiKey.stringEncryptor();

  @Id
  @Column(name = "id_web_push_vapid_key")
  private Integer idWebPushVapidKey;

  /** Uncompressed P-256 point {@code 0x04 || X || Y}, 65 bytes, base64url without padding. */
  @Column(name = "public_key", nullable = false, length = 100)
  private String publicKey;

  @JsonIgnore
  @Column(name = "private_key", nullable = false, length = 512)
  private String privateKey;

  @Column(name = "created_at", nullable = false)
  private LocalDateTime createdAt;

  protected WebPushVapidKey() {
  }

  public String getPublicKey() {
    return publicKey;
  }

  public LocalDateTime getCreatedAt() {
    return createdAt;
  }

  /**
   * Decrypts the private scalar.
   *
   * @return the 32-byte scalar as base64url
   * @throws org.jasypt.exceptions.EncryptionOperationNotPossibleException when the encryption key changed
   */
  public String decryptPrivateKey() {
    return ENCRYPTOR.decrypt(privateKey);
  }

  /**
   * Encrypts a private scalar for storage, used by the native insert of a newly generated pair.
   *
   * @param privateKeyBase64Url the 32-byte scalar as base64url
   * @return the encrypted value of the column {@code private_key}
   */
  public static String encryptPrivateKey(String privateKeyBase64Url) {
    return ENCRYPTOR.encrypt(privateKeyBase64Url);
  }
}
