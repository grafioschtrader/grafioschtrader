package grafiosch.webpush;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPrivateKeySpec;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.EllipticCurve;
import java.util.Arrays;
import java.util.Base64;

/**
 * The NIST P-256 curve in the raw forms Web Push uses: a public key as the uncompressed point {@code 0x04 || X || Y} of
 * 65 bytes and a private key as its 32-byte scalar. The JDK works with X.509 and PKCS#8 encodings instead, which are
 * never used on the wire.
 */
public final class P256 {
  public static final int POINT_LENGTH = 65;
  private static final int COORDINATE_LENGTH = 32;
  private static final ECParameterSpec SPEC = loadSpec();

  private P256() {
  }

  private static ECParameterSpec loadSpec() {
    try {
      AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
      parameters.init(new ECGenParameterSpec("secp256r1"));
      return parameters.getParameterSpec(ECParameterSpec.class);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("The JDK offers no secp256r1", e);
    }
  }

  /** A new random key pair. */
  public static KeyPair generate() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec("secp256r1"));
      return generator.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * The uncompressed point of a public key, built from {@code getW()} with each coordinate left-padded to 32 bytes.
   * {@code getEncoded()} would return X.509/SPKI.
   */
  public static byte[] encodePoint(ECPublicKey publicKey) {
    byte[] point = new byte[POINT_LENGTH];
    point[0] = 0x04;
    copyUnsigned(publicKey.getW().getAffineX(), point, 1);
    copyUnsigned(publicKey.getW().getAffineY(), point, 1 + COORDINATE_LENGTH);
    return point;
  }

  /** The 32-byte scalar of a private key. */
  public static byte[] encodeScalar(ECPrivateKey privateKey) {
    byte[] scalar = new byte[COORDINATE_LENGTH];
    copyUnsigned(privateKey.getS(), scalar, 0);
    return scalar;
  }

  private static void copyUnsigned(BigInteger value, byte[] target, int offset) {
    byte[] bytes = value.toByteArray();
    int start = bytes.length > COORDINATE_LENGTH ? bytes.length - COORDINATE_LENGTH : 0;
    int length = bytes.length - start;
    System.arraycopy(bytes, start, target, offset + COORDINATE_LENGTH - length, length);
  }

  /**
   * Decodes an uncompressed point and checks that it lies on the curve.
   *
   * @throws IllegalArgumentException when it is not 65 bytes starting with {@code 0x04} or not a point of P-256
   */
  public static ECPublicKey decodePoint(byte[] point) {
    if (point == null || point.length != POINT_LENGTH || point[0] != 0x04) {
      throw new IllegalArgumentException("Not an uncompressed P-256 point");
    }
    BigInteger x = new BigInteger(1, Arrays.copyOfRange(point, 1, 1 + COORDINATE_LENGTH));
    BigInteger y = new BigInteger(1, Arrays.copyOfRange(point, 1 + COORDINATE_LENGTH, POINT_LENGTH));
    if (!isOnCurve(x, y)) {
      throw new IllegalArgumentException("Point is not on P-256");
    }
    try {
      return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), SPEC));
    } catch (GeneralSecurityException e) {
      throw new IllegalArgumentException(e);
    }
  }

  /** Builds the private key of a 32-byte scalar. */
  public static ECPrivateKey decodeScalar(byte[] scalar) {
    try {
      return (ECPrivateKey) KeyFactory.getInstance("EC")
          .generatePrivate(new ECPrivateKeySpec(new BigInteger(1, scalar), SPEC));
    } catch (GeneralSecurityException e) {
      throw new IllegalArgumentException(e);
    }
  }

  /** Whether (x, y) satisfies y² = x³ + ax + b over the prime field of P-256. */
  static boolean isOnCurve(BigInteger x, BigInteger y) {
    EllipticCurve curve = SPEC.getCurve();
    BigInteger p = ((ECFieldFp) curve.getField()).getP();
    if (x.signum() < 0 || x.compareTo(p) >= 0 || y.signum() < 0 || y.compareTo(p) >= 0) {
      return false;
    }
    BigInteger left = y.multiply(y).mod(p);
    BigInteger right = x.pow(3).add(curve.getA().multiply(x)).add(curve.getB()).mod(p);
    return left.equals(right);
  }

  /** Base64url without padding, the encoding of every key in Web Push. */
  public static String base64Url(byte[] value) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
  }

  /**
   * Decodes base64url with or without padding.
   *
   * @throws IllegalArgumentException for an invalid encoding
   */
  public static byte[] fromBase64Url(String value) {
    return Base64.getUrlDecoder().decode(value);
  }
}
