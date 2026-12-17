package grafioschtrader.ppimport;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.UUID;

import org.springframework.stereotype.Component;

import grafioschtrader.dto.PpImportMapping;
import tools.jackson.databind.ObjectMapper;

/**
 * Issues a single-use receipt after the dry-run transaction has rolled back. Only digests and caller IDs stay in this
 * JVM. Expiry, eviction or a restart require a fresh dry run. Validation still runs again at import.
 */
@Component
final class PpDryRunProof {
  private static final int MAX_RECEIPTS = 4096;
  private static final Duration VALIDITY = Duration.ofMinutes(30);
  private final ObjectMapper mapper;
  private final LinkedHashMap<String, Receipt> receipts = new LinkedHashMap<>();

  private record Receipt(int user, int tenant, String file, String choices, Instant expires) {
  }

  /**
   * Use the application serializer for stable comparison of submitted choices.
   *
   * @param mapper configured JSON mapper
   */
  PpDryRunProof(ObjectMapper mapper) {
    this.mapper = mapper;
  }

  /**
   * Bind a successful rehearsal to the file and deserialized choices.
   *
   * @param user    acting user id
   * @param tenant  tenant id
   * @param file    digest of the uploaded bytes, see {@link #fileDigest}
   * @param mapping validated decisions
   * @return expiring single-use token
   */
  String issue(int user, int tenant, String file, PpImportMapping mapping, String zone) {
    String token = UUID.randomUUID().toString();
    var receipt = new Receipt(user, tenant, file, digest(mapper.writeValueAsBytes(new Object[] { mapping, zone })),
        Instant.now().plus(VALIDITY));
    synchronized (receipts) {
      if (receipts.size() >= MAX_RECEIPTS) {
        receipts.pollFirstEntry();
      }
      receipts.put(token, receipt);
    }
    return token;
  }

  /**
   * Claim a receipt atomically before writing.
   *
   * @param token   submitted receipt
   * @param user    acting user id
   * @param tenant  tenant id
   * @param file    digest of the uploaded bytes, see {@link #fileDigest}
   * @param mapping submitted choices
   * @throws grafiosch.exceptions.DataViolationException if expired, reused or mismatched
   */
  void consume(String token, int user, int tenant, String file, PpImportMapping mapping, String zone) {
    Receipt receipt;
    synchronized (receipts) {
      receipt = receipts.remove(token);
    }
    if (receipt == null || receipt.user() != user || receipt.tenant() != tenant
        || !receipt.expires().isAfter(Instant.now()) || !receipt.file().equals(file)
        || !receipt.choices().equals(digest(mapper.writeValueAsBytes(new Object[] { mapping, zone })))) {
      throw PpFileReader.invalid("dryrun.required");
    }
  }

  /**
   * Identify an upload by its digest, so that a background import retains no copy of the original file.
   *
   * @param bytes uploaded bytes, including any encryption
   * @return hexadecimal SHA-256 digest
   */
  static String fileDigest(byte[] bytes) {
    return digest(bytes);
  }

  private static String digest(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException(ex);
    }
  }
}
