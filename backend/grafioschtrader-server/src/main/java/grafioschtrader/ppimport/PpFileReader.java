package grafioschtrader.ppimport;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.zip.ZipInputStream;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

import com.google.protobuf.CodedInputStream;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.ppimport.PpWire.PClient;

/** Recognizes PP containers by content. No archive entry is extracted to disk. */
public final class PpFileReader {
  /** Cap total expanded input across all archive entries, including ignored entries. */
  private static final int MAX_EXPANDED_BYTES = 256 * 1024 * 1024;
  /** Iteration count fixed by the PP encrypted container format. */
  private static final int PBKDF2_ITERATIONS = 65_536;
  private static final byte[] SALT = { 112, 67, 103, 107, -92, -125, -112, -95, -97, -114, 117, -56, -53, -69, -25,
      -28 };
  private static final String MAGIC = "PPPBV1";
  private final int budget;

  /**
   * Decoded PP document.
   *
   * @param format detected container format
   * @param client wire model
   */
  public record Document(String format, PClient client) {
  }

  /**
   * Decrypted and unpacked protobuf payload, ready to be parsed without password or container.
   *
   * @param format        detected container format
   * @param data          protobuf bytes, optionally preceded by the PP magic
   * @param optionalMagic whether the payload may lack the PP magic, as inside an encrypted container
   */
  public record Unpacked(String format, byte[] data, boolean optionalMagic) {
  }

  /**
   * Use the standard expansion limit.
   */
  public PpFileReader() {
    this(MAX_EXPANDED_BYTES);
  }

  /**
   * Configure a custom expansion limit for boundary tests.
   *
   * @param budget maximum expanded bytes across archive entries
   */
  PpFileReader(int budget) {
    this.budget = budget;
  }

  /**
   * Decode a supported container without disclosing parser input.
   *
   * @param content  uploaded bytes
   * @param password optional decryption password
   * @return decoded document
   * @throws grafiosch.exceptions.DataViolationException on invalid, oversized or unsupported input
   */
  public Document read(byte[] content, String password) {
    var unpacked = unpack(content, password);
    try {
      return parse(unpacked);
    } finally {
      if (unpacked.data() != content)
        Arrays.fill(unpacked.data(), (byte) 0);
    }
  }

  /**
   * Parse a payload that {@link #unpack} produced.
   *
   * @param unpacked protobuf payload and its container format
   * @return decoded document
   * @throws grafiosch.exceptions.DataViolationException on invalid input
   */
  public Document parse(Unpacked unpacked) {
    try {
      return parse(unpacked.data(), unpacked.format(), unpacked.optionalMagic());
    } catch (IOException _) {
      throw invalid("unknown.format");
    }
  }

  /**
   * Decrypt and unpack a supported container into its protobuf payload, so that neither the password nor the original
   * file has to be kept until the payload is parsed.
   *
   * @param content  uploaded bytes
   * @param password optional decryption password
   * @return the payload; for an unpacked protobuf file the uploaded array itself
   * @throws grafiosch.exceptions.DataViolationException on invalid, oversized or unsupported input
   */
  public Unpacked unpack(byte[] content, String password) {
    try {
      if (starts(content, "PORTFOLIO")) {
        byte[] plain = decrypt(content, password);
        try {
          if (plain.length < 8) {
            throw invalid("wrong.password");
          }
          return switch (ByteBuffer.wrap(plain).getInt()) {
          case 1 -> throw invalid("xml.not.supported");
          case 2 -> archive(plain, 8);
          default -> throw invalid("wrong.password");
          };
        } finally {
          Arrays.fill(plain, (byte) 0);
        }
      }
      if (starts(content, "PK\003\004")) {
        return archive(content, 0);
      }
      return new Unpacked("Protobuf", content, false);
    } catch (BadPaddingException _) {
      throw invalid("wrong.password");
    } catch (IOException | GeneralSecurityException _) {
      throw invalid("unknown.format");
    }
  }

  private byte[] decrypt(byte[] input, String password) throws GeneralSecurityException {
    if (input.length < 42 || (input.length - 26) % 16 != 0 || (input[9] != 0 && input[9] != 1)) {
      throw invalid("unknown.format");
    }
    char[] chars = password == null ? new char[0] : password.toCharArray();
    PBEKeySpec spec = new PBEKeySpec(chars, SALT, PBKDF2_ITERATIONS, input[9] == 0 ? 128 : 256);
    Arrays.fill(chars, '\0');
    byte[] key = null;
    try {
      key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).getEncoded();
      Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
      cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(input, 10, 16));
      return cipher.doFinal(input, 26, input.length - 26);
    } finally {
      spec.clearPassword();
      if (key != null) {
        Arrays.fill(key, (byte) 0);
      }
    }
  }

  private Unpacked archive(byte[] content, int offset) throws IOException {
    boolean encrypted = offset != 0;
    try (var zip = new ZipInputStream(new ByteArrayInputStream(content, offset, content.length - offset))) {
      int remaining = budget;
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        if (entry.getName().equals("data.xml")) {
          throw invalid("xml.not.supported");
        }
        // Bound skipped entries too. getNextEntry alone would inflate them without a limit.
        byte[] bytes = zip.readNBytes(remaining + 1);
        remaining -= bytes.length;
        if (remaining < 0) {
          throw invalid("oversize");
        }
        if (entry.getName().equals(encrypted ? "data" : "data.portfolio")) {
          return new Unpacked(encrypted ? "AES-" + (content[9] == 0 ? 128 : 256) : "ZIP", bytes, encrypted);
        }
      }
    }
    throw invalid("unknown.format");
  }

  private Document parse(byte[] data, String format, boolean optionalMagic) throws IOException {
    if (starts(data, "<?xml") || starts(data, "<client")) {
      throw invalid("xml.not.supported");
    }
    int skip = starts(data, MAGIC) ? MAGIC.length() : 0;
    if (!optionalMagic && skip == 0) {
      throw invalid("unknown.format");
    }
    PClient client = PClient.parseFrom(CodedInputStream.newInstance(data, skip, data.length - skip));
    if (client.getVersion() <= 0) {
      throw invalid("unknown.format");
    }
    return new Document(format, client);
  }

  private static boolean starts(byte[] data, String prefix) {
    return data.length >= prefix.length()
        && prefix.equals(new String(data, 0, prefix.length(), StandardCharsets.US_ASCII));
  }

  /**
   * Create a localizable validation error for the upload field.
   *
   * @param key PP message suffix
   * @return exception with the PP file label
   */
  public static DataViolationException invalid(String key) {
    return new DataViolationException("pp.file", "gt.ppimport." + key, null);
  }
}
