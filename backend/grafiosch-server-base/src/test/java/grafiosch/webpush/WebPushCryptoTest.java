package grafiosch.webpush;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.KeyPair;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The payload encryption against the published test vector of RFC 8291, Appendix A and Section 5. */
class WebPushCryptoTest {
  private static final String PLAINTEXT = "V2hlbiBJIGdyb3cgdXAsIEkgd2FudCB0byBiZSBhIHdhdGVybWVsb24";
  private static final String AS_PUBLIC = "BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8";
  private static final String AS_PRIVATE = "yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw";
  private static final String UA_PUBLIC = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4";
  private static final String SALT = "DGv6ra1nlYgDCS1FRnbzlw";
  private static final String AUTH_SECRET = "BTBZMqHH6r4Tts7J_aSIgg";
  private static final String BODY = "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN";

  @Test
  @DisplayName("Reproduces the message body of RFC 8291 byte for byte, with record size 4096")
  void reproducesRfc8291Body() {
    ECPublicKey asPublic = P256.decodePoint(P256.fromBase64Url(AS_PUBLIC));
    ECPrivateKey asPrivate = P256.decodeScalar(P256.fromBase64Url(AS_PRIVATE));
    byte[] body = WebPushCrypto.encrypt(P256.fromBase64Url(UA_PUBLIC), P256.fromBase64Url(AUTH_SECRET),
        P256.fromBase64Url(PLAINTEXT), new KeyPair(asPublic, asPrivate), P256.fromBase64Url(SALT));
    assertThat(P256.base64Url(body)).isEqualTo(BODY);
    assertThat(((body[16] & 0xff) << 24) | ((body[17] & 0xff) << 16) | ((body[18] & 0xff) << 8) | (body[19] & 0xff))
        .isEqualTo(4096);
  }

  @Test
  @DisplayName("The public point of a key survives encoding and decoding, both coordinates padded to 32 bytes")
  void pointRoundTrip() {
    for (int i = 0; i < 20; i++) {
      ECPublicKey key = (ECPublicKey) P256.generate().getPublic();
      byte[] point = P256.encodePoint(key);
      assertThat(point).hasSize(65);
      assertThat(P256.decodePoint(point).getW()).isEqualTo(key.getW());
    }
  }
}
