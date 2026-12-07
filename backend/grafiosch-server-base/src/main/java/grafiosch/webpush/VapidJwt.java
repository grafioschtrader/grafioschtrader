package grafiosch.webpush;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.ConcurrentHashMap;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/**
 * VAPID authorization of a push request, RFC 8292. The JWT is signed with ES256 through Nimbus, which produces the JOSE
 * signature {@code R || S}. A token is cached per pair of public key and audience and reused until one hour before it
 * expires; the public key in the cache key makes a token of a replaced key pair unusable even without
 * {@link #clear()}.
 */
public class VapidJwt {
  static final Duration LIFETIME = Duration.ofHours(12);
  private static final Duration RENEW_BEFORE = Duration.ofHours(1);

  private record CacheKey(String publicKey, String audience) {
  }

  private record CachedToken(String jwt, Instant expiresAt) {
  }

  private final ConcurrentHashMap<CacheKey, CachedToken> cache = new ConcurrentHashMap<>();

  /**
   * The value of the {@code Authorization} header for a request to the endpoint.
   *
   * @param endpoint the push service URL of the subscription
   * @param keys     the key pair of the instance
   * @param subject  the contact of the instance, {@code g.public.base.url}
   * @param now      the current time
   * @return {@code vapid t=<jwt>, k=<public key>}
   */
  public String authorization(URI endpoint, VapidKeys keys, String subject, Instant now) {
    return "vapid t=" + token(endpoint, keys, subject, now) + ", k=" + keys.publicKey();
  }

  String token(URI endpoint, VapidKeys keys, String subject, Instant now) {
    CacheKey key = new CacheKey(keys.publicKey(), audience(endpoint));
    CachedToken cached = cache.get(key);
    if (cached == null || !now.isBefore(cached.expiresAt().minus(RENEW_BEFORE))) {
      cached = sign(key.audience(), keys, subject, now);
      cache.put(key, cached);
    }
    return cached.jwt();
  }

  /** Scheme and host of the endpoint, with the port only when it is not 443. */
  static String audience(URI endpoint) {
    int port = endpoint.getPort();
    return endpoint.getScheme() + "://" + endpoint.getHost() + (port == -1 || port == 443 ? "" : ":" + port);
  }

  private static CachedToken sign(String audience, VapidKeys keys, String subject, Instant now) {
    Instant expiresAt = now.plus(LIFETIME);
    JWTClaimsSet claims = new JWTClaimsSet.Builder().audience(audience).expirationTime(Date.from(expiresAt))
        .subject(subject).build();
    SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).type(JOSEObjectType.JWT).build(), claims);
    try {
      jwt.sign(new ECDSASigner(keys.privateKey()));
    } catch (JOSEException e) {
      throw new IllegalStateException("VAPID signature failed", e);
    }
    return new CachedToken(jwt.serialize(), expiresAt);
  }

  /** Forgets every cached token, after a rotation of the key pair. */
  public void clear() {
    cache.clear();
  }
}
