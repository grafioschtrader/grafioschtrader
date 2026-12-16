package grafioschtrader.ppimport;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import grafiosch.exceptions.DataViolationException;

@DisplayName("Portfolio Performance container compatibility")
class PpFileReaderTest {
  private final PpFileReader reader = new PpFileReader();

  static byte[] fixture(int version, String suffix) throws IOException {
    String name = "/testdata/portfolioperformance/pp/client" + version + "." + suffix;
    try (var stream = PpFileReaderTest.class.getResourceAsStream(name)) {
      assertNotNull(stream, name);
      return stream.readAllBytes();
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {52, 53, 69})
  void encryptedAndZippedFilesHaveIdenticalContent(int version) throws IOException {
    var zipped = reader.read(fixture(version, "binary.portfolio"), null);
    assertEquals("ZIP", zipped.format());
    assertEquals(version, zipped.client().getVersion());
    assertEquals(version == 69 ? 1 : 4, zipped.client().getInstrumentsCount());
    byte[] encrypted = fixture(version, "binary+pwd.portfolio");
    assertEquals(zipped.client(), reader.read(encrypted, "123456").client());
    rejects(reader, encrypted, "bad", "wrong.password");
    rejects(reader, fixture(version, "xml"), null, "xml.not.supported");
    if (version < 69) {
      var bookings = PpModelConverter.convert(zipped.client()).bookings();
      assertEquals(2, bookings.size());
      var delivery = bookings.stream().filter(b -> b.kind() == PpWire.Entry.Kind.INBOUND_DELIVERY)
          .findFirst().orElseThrow();
      assertEquals(0.09, delivery.shares());
      assertEquals(10, delivery.fees());
      rejects(reader, fixture(version, "xml+pwd.portfolio"), "123456", "xml.not.supported");
    }
  }

  @Test
  void bareProtobufAndMalformedInputs() throws IOException {
    var bytes = new ByteArrayOutputStream();
    bytes.write("PPPBV1".getBytes(StandardCharsets.US_ASCII));
    bytes.write(new byte[]{8, 69});
    assertEquals(69, reader.read(bytes.toByteArray(), null).client().getVersion());
    rejects(reader, new byte[]{1, 2}, null, "unknown.format");
    rejects(new PpFileReader(32), fixture(69, "binary.portfolio"), null, "oversize");
    bytes.reset();
    try (var zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry("data.xml"));
    }
    rejects(reader, bytes.toByteArray(), null, "xml.not.supported");
  }

  private void rejects(PpFileReader parser, byte[] bytes, String password, String key) {
    var failure = assertThrows(DataViolationException.class, () -> parser.read(bytes, password));
    assertEquals("gt.ppimport." + key, failure.getDataViolation().getFirst().getMessageKey());
  }
}
