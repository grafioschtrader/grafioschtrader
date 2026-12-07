package grafiosch.webpush;

import java.security.interfaces.ECPrivateKey;

/**
 * The usable VAPID key pair of the instance.
 *
 * @param publicKey  uncompressed public point as base64url, as served to the clients and sent in {@code k=}
 * @param privateKey the decrypted private key
 */
public record VapidKeys(String publicKey, ECPrivateKey privateKey) {
  @Override
  public String toString() {
    return "VapidKeys[" + publicKey + "]";
  }
}
