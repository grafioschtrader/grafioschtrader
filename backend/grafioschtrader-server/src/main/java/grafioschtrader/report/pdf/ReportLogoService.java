package grafioschtrader.report.pdf;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import javax.imageio.ImageIO;

import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import grafiosch.exceptions.DataViolationException;

/**
 * Logo of the PDF report, one per tenant in the column {@code tenant.report_logo}. The column is deliberately not mapped
 * on {@code Tenant}: the entity is loaded for most requests and sent to the frontend, and a mapped BLOB would travel
 * with every load. {@link JdbcTemplate} is used instead of a native {@code @Modifying} query, because Hibernate evicts
 * every second-level cache region on a native bulk update without declared query spaces.
 */
@Service
public class ReportLogoService {
  /** Largest accepted file, small enough to keep every report and the data export light. */
  public static final int MAX_BYTES = 200 * 1024;
  public static final int MIN_PIXELS = 32;
  public static final int MAX_PIXELS = 2000;

  private static final byte[] PNG = { (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A };
  private static final byte[] JPEG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF };
  private static final String FIELD = "report.logo";

  private final JdbcTemplate jdbcTemplate;

  public ReportLogoService(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  /**
   * Reads the logo of a tenant.
   *
   * @param idTenant the tenant
   * @return the stored image bytes, null without logo
   */
  public byte[] get(Integer idTenant) {
    List<byte[]> result = jdbcTemplate.query("SELECT report_logo FROM tenant WHERE id_tenant = ?",
        (rs, _) -> rs.getBytes(1), idTenant);
    return result.isEmpty() ? null : result.getFirst();
  }

  /**
   * Validates and stores the logo of a tenant, replacing a previous one.
   *
   * @param idTenant the tenant
   * @param image    the uploaded file; its declared content type is ignored, the magic bytes decide
   * @throws DataViolationException when the file is too large, neither PNG nor JPEG, or of unsuitable dimensions
   */
  public void save(Integer idTenant, byte[] image) {
    validate(image);
    jdbcTemplate.update("UPDATE tenant SET report_logo = ? WHERE id_tenant = ?", image, idTenant);
  }

  /** Removes the logo of a tenant; the report is then produced without one. */
  public void delete(Integer idTenant) {
    jdbcTemplate.update("UPDATE tenant SET report_logo = NULL WHERE id_tenant = ?", idTenant);
  }

  static void validate(byte[] image) {
    if (image == null || image.length == 0 || image.length > MAX_BYTES) {
      throw new DataViolationException(FIELD, "gt.report.logo.size", new Object[] { MAX_BYTES / 1024 });
    }
    if (mediaType(image) == null) {
      throw new DataViolationException(FIELD, "gt.report.logo.format", null);
    }
    BufferedImage decoded;
    try {
      decoded = ImageIO.read(new ByteArrayInputStream(image));
    } catch (IOException e) {
      decoded = null;
    }
    if (decoded == null || outside(decoded.getWidth()) || outside(decoded.getHeight())) {
      throw new DataViolationException(FIELD, "gt.report.logo.dimensions", new Object[] { MIN_PIXELS, MAX_PIXELS });
    }
  }

  private static boolean outside(int pixels) {
    return pixels < MIN_PIXELS || pixels > MAX_PIXELS;
  }

  /**
   * Content type of stored logo bytes, derived from their magic bytes, since no type is stored.
   *
   * @param image the image bytes
   * @return PNG or JPEG, null for any other content
   */
  public static MediaType mediaType(byte[] image) {
    if (startsWith(image, PNG)) {
      return MediaType.IMAGE_PNG;
    }
    return startsWith(image, JPEG) ? MediaType.IMAGE_JPEG : null;
  }

  private static boolean startsWith(byte[] image, byte[] magic) {
    return image != null && image.length >= magic.length
        && Arrays.equals(image, 0, magic.length, magic, 0, magic.length);
  }
}
