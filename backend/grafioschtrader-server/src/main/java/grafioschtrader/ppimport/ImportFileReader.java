package grafioschtrader.ppimport;

import java.util.List;

import org.springframework.stereotype.Component;

/** Recognize content before falling back to the binary Portfolio Performance reader. */
@Component
public final class ImportFileReader {
  public interface Reader {
    boolean accepts(byte[] content);

    ImportDocument read(byte[] content, ImportContext context);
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
}
