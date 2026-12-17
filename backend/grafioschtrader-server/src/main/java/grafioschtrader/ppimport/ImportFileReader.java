package grafioschtrader.ppimport;

import java.util.Arrays;
import java.util.List;

import org.springframework.stereotype.Component;

/** Recognize content before falling back to the binary Portfolio Performance reader. */
@Component
public final class ImportFileReader {
  public interface Reader {
    boolean accepts(byte[] content);

    ImportDocument read(byte[] content, ImportContext context);
  }

  /**
   * Content that can be read without password or container: the decrypted protobuf of a PP file, or the text of a
   * tracker export. A background import keeps only this between the upload and its worker.
   *
   * @param pp   the unpacked PP payload, null for a tracker export
   * @param text the tracker export, null for a PP file
   */
  public record Payload(PpFileReader.Unpacked pp, byte[] text) {
    /** @return retained size in bytes */
    public int size() {
      return pp != null ? pp.data().length : text.length;
    }

    /** Overwrite the retained bytes once the payload is no longer needed. */
    public void erase() {
      Arrays.fill(pp != null ? pp.data() : text, (byte) 0);
    }
  }

  private final List<Reader> readers;

  public ImportFileReader(List<Reader> readers) {
    this.readers = List.copyOf(readers);
  }

  public ImportDocument read(byte[] content, String password, ImportContext context) {
    for (var reader : readers) {
      if (reader.accepts(content))
        return reader.read(content, context);
    }
    var pp = new PpFileReader().read(content, password);
    var data = PpModelConverter.convert(pp.client());
    return new ImportDocument(pp.format(), data.version(), data);
  }

  /**
   * Decrypt and unpack an upload into a payload that owns its bytes, independent of the uploaded array.
   *
   * @param content  uploaded bytes
   * @param password optional decryption password of a PP file
   * @return payload with its own copy of the content
   * @throws grafiosch.exceptions.DataViolationException on invalid, oversized or unsupported input
   */
  public Payload unpack(byte[] content, String password) {
    for (var reader : readers) {
      if (reader.accepts(content))
        return new Payload(null, content.clone());
    }
    var unpacked = new PpFileReader().unpack(content, password);
    return new Payload(unpacked.data() == content
        ? new PpFileReader.Unpacked(unpacked.format(), content.clone(), unpacked.optionalMagic())
        : unpacked, null);
  }

  /**
   * Read a payload of {@link #unpack}.
   *
   * @param payload retained content
   * @param context caller's calendar, currencies and language captured at upload
   * @return converted document
   */
  public ImportDocument read(Payload payload, ImportContext context) {
    if (payload.pp() == null) {
      for (var reader : readers) {
        if (reader.accepts(payload.text()))
          return reader.read(payload.text(), context);
      }
      throw PpFileReader.invalid("unknown.format");
    }
    var pp = new PpFileReader().parse(payload.pp());
    var data = PpModelConverter.convert(pp.client());
    return new ImportDocument(pp.format(), data.version(), data);
  }
}
