package grafiosch.webpush;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Payload encryption of Web Push, RFC 8291 with the content coding {@code aes128gcm} of RFC 8188, using the JDK only.
 * Every message gets a new ephemeral key pair and a new salt, and is sent as one record of record size 4096.
 */
public final class WebPushCrypto {
  /** Record size written into the header; it is not shortened to the plaintext length. */
  static final int RECORD_SIZE = 4096;
  private static final int SALT_LENGTH = 16;
  private static final int AUTH_SECRET_LENGTH = 16;
  private static final byte LAST_RECORD_DELIMITER = 0x02;
  private static final SecureRandom RANDOM = new SecureRandom();

  private WebPushCrypto() {
  }

  /**
   * Encrypts a plaintext for one subscription.
   *
   * @param uaPublic   the decoded {@code p256dh} of the subscription, an uncompressed point of 65 bytes
   * @param authSecret the decoded {@code auth} of the subscription, 16 bytes
   * @param plaintext  the payload
   * @return the request body: salt, record size, key id length, ephemeral public key and ciphertext
   */
  public static byte[] encrypt(byte[] uaPublic, byte[] authSecret, byte[] plaintext) {
    byte[] salt = new byte[SALT_LENGTH];
    RANDOM.nextBytes(salt);
    return encrypt(uaPublic, authSecret, plaintext, P256.generate(), salt);
  }

  /**
   * The encryption with given ephemeral key pair and salt, so the test vector of RFC 8291 Appendix A can be reproduced
   * byte for byte.
   */
  static byte[] encrypt(byte[] uaPublic, byte[] authSecret, byte[] plaintext, KeyPair ephemeral, byte[] salt) {
    if (authSecret.length != AUTH_SECRET_LENGTH || salt.length != SALT_LENGTH) {
      throw new IllegalArgumentException("Invalid auth secret or salt length");
    }
    try {
      ECPublicKey uaKey = P256.decodePoint(uaPublic);
      byte[] asPublic = P256.encodePoint((ECPublicKey) ephemeral.getPublic());
      KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
      agreement.init(ephemeral.getPrivate());
      agreement.doPhase(uaKey, true);
      // Without an algorithm name the shared secret is the raw X coordinate of 32 bytes
      byte[] ecdhSecret = agreement.generateSecret();

      byte[] prkKey = hmac(authSecret, ecdhSecret);
      byte[] keyInfo = concat("WebPush: info".getBytes(StandardCharsets.US_ASCII), new byte[] { 0 }, uaPublic,
          asPublic, new byte[] { 1 });
      byte[] ikm = hmac(prkKey, keyInfo);
      byte[] prk = hmac(salt, ikm);
      byte[] cek = Arrays.copyOf(hmac(prk, info("Content-Encoding: aes128gcm")), 16);
      byte[] nonce = Arrays.copyOf(hmac(prk, info("Content-Encoding: nonce")), 12);

      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
      byte[] ciphertext = cipher.doFinal(concat(plaintext, new byte[] { LAST_RECORD_DELIMITER }));

      ByteBuffer header = ByteBuffer.allocate(SALT_LENGTH + 4 + 1 + asPublic.length);
      header.put(salt).putInt(RECORD_SIZE).put((byte) asPublic.length).put(asPublic);
      return concat(header.array(), ciphertext);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Web Push encryption failed", e);
    }
  }

  private static byte[] info(String label) {
    return concat(label.getBytes(StandardCharsets.US_ASCII), new byte[] { 0, 1 });
  }

  private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(key, "HmacSHA256"));
    return mac.doFinal(data);
  }

  private static byte[] concat(byte[]... parts) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (byte[] part : parts) {
      out.writeBytes(part);
    }
    return out.toByteArray();
  }
}
