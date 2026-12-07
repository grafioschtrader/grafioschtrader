package grafiosch.webpush;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.security.KeyPair;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jwt.SignedJWT;

/** VAPID tokens of RFC 8292: signature, claims and the cache across a rotation of the key pair. */
class VapidJwtTest {
  private static final URI ENDPOINT = URI.create("https://web.push.apple.com/QGuQyavXutnMH6_ABC");
  private static final String SUBJECT = "https://gt.example.org/grafioschtrader";

  private static VapidKeys keys(KeyPair pair) {
    return new VapidKeys(P256.base64Url(P256.encodePoint((ECPublicKey) pair.getPublic())),
        (ECPrivateKey) pair.getPrivate());
  }

  @Test
  @DisplayName("The token verifies with the public key and carries endpoint origin, expiry and subject")
  void tokenVerifiesWithClaims() throws Exception {
    KeyPair pair = P256.generate();
    Instant now = Instant.parse("2026-12-07T10:00:00Z");
    SignedJWT jwt = SignedJWT.parse(new VapidJwt().token(ENDPOINT, keys(pair), SUBJECT, now));
    assertThat(jwt.verify(new ECDSAVerifier((ECPublicKey) pair.getPublic()))).isTrue();
    assertThat(jwt.getJWTClaimsSet().getAudience()).containsExactly("https://web.push.apple.com");
    assertThat(jwt.getJWTClaimsSet().getSubject()).isEqualTo(SUBJECT);
    Duration lifetime = Duration.between(now, jwt.getJWTClaimsSet().getExpirationTime().toInstant());
    assertThat(lifetime).isPositive().isLessThanOrEqualTo(Duration.ofHours(24));
  }

  @Test
  @DisplayName("The audience keeps a port other than 443")
  void audienceWithPort() {
    assertThat(VapidJwt.audience(URI.create("https://push.example.org:8443/x"))).isEqualTo("https://push.example.org:8443");
    assertThat(VapidJwt.audience(URI.create("https://fcm.googleapis.com:443/fcm/send/x")))
        .isEqualTo("https://fcm.googleapis.com");
  }

  @Test
  @DisplayName("A cached token is reused for the same key, and no token of a rotated key is used")
  void cacheAcrossRotation() throws Exception {
    VapidJwt vapid = new VapidJwt();
    Instant now = Instant.parse("2026-12-07T10:00:00Z");
    KeyPair oldPair = P256.generate();
    String first = vapid.token(ENDPOINT, keys(oldPair), SUBJECT, now);
    assertThat(vapid.token(ENDPOINT, keys(oldPair), SUBJECT, now.plus(Duration.ofHours(5)))).isEqualTo(first);
    assertThat(vapid.token(ENDPOINT, keys(oldPair), SUBJECT, now.plus(Duration.ofHours(11)))).isNotEqualTo(first);

    KeyPair newPair = P256.generate();
    String rotated = vapid.token(ENDPOINT, keys(newPair), SUBJECT, now);
    assertThat(SignedJWT.parse(rotated).verify(new ECDSAVerifier((ECPublicKey) newPair.getPublic()))).isTrue();
    assertThat(vapid.authorization(ENDPOINT, keys(newPair), SUBJECT, now))
        .endsWith(", k=" + keys(newPair).publicKey());
  }
}
