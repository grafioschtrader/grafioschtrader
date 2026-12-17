package grafioschtrader.ppimport;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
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

  @Test
  @DisplayName("Same transfer portfolio in three containers")
  void sameTransferPortfolioInThreeContainers() throws IOException {
    var plain = sample("security-test", null);
    var zipped = sample("security-test-zip", null);
    var encrypted = sample("security-test-aes256", "pp-fixture");
    assertEquals("AES-256", encrypted.format());
    assertEquals("ZIP", zipped.format());
    assertEquals(plain.client(), zipped.client());
    assertEquals(PpModelConverter.convert(plain.client()), PpModelConverter.convert(encrypted.client()));
    assertEquals(6, plain.client().getEntriesCount());
    assertEquals(5000, sample("benchmark", null).client().getEntriesCount());
  }

  private PpFileReader.Document sample(String name, String password) throws IOException {
    try (var input = getClass().getResourceAsStream("/testdata/portfolioperformance/" + name + ".portfolio")) {
      assertNotNull(input, name);
      return reader.read(input.readAllBytes(), password);
    }
  }

  static byte[] fixture(int version, String suffix) throws IOException {
    String name = "/testdata/portfolioperformance/pp/client" + version + "." + suffix;
    try (var stream = PpFileReaderTest.class.getResourceAsStream(name)) {
      assertNotNull(stream, name);
      return stream.readAllBytes();
    }
  }

  @Test
  @DisplayName("A background job reads the unpacked payload without password or original file")
  void unpackedPayloadReadsLikeTheUpload() throws IOException {
    var files = new ImportFileReader(List.of());
    byte[] encrypted = fixture(53, "binary+pwd.portfolio");
    var payload = files.unpack(encrypted, "123456");
    Arrays.fill(encrypted, (byte) 0);
    var document = files.read(payload, null);
    assertTrue(document.format().startsWith("AES-"), document.format());
    assertEquals(files.read(fixture(53, "binary.portfolio"), null, null).data(), document.data());

    var bytes = new ByteArrayOutputStream();
    bytes.write("PPPBV1".getBytes(StandardCharsets.US_ASCII));
    bytes.write(new byte[] { 8, 69 });
    byte[] bare = bytes.toByteArray();
    var copy = files.unpack(bare, null);
    assertNotSame(bare, copy.pp().data());
    assertEquals(bare.length, copy.size());
    copy.erase();
    assertArrayEquals(new byte[bare.length], copy.pp().data());
    assertEquals(69, files.read(bare, null, null).version());
  }

  @ParameterizedTest
  @DisplayName("Encrypted and zipped PP files decode to the same client")
  @ValueSource(ints = { 52, 53, 69 })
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
      var delivery = bookings.stream().filter(b -> b.kind() == PpClientData.PpBooking.Kind.INBOUND_DELIVERY).findFirst()
          .orElseThrow();
      assertEquals(0.09, delivery.shares());
      assertEquals(10, delivery.fees());
      rejects(reader, fixture(version, "xml+pwd.portfolio"), "123456", "xml.not.supported");
    }
  }

  @Test
  @DisplayName("Bare protobuf and malformed inputs")
  void bareProtobufAndMalformedInputs() throws IOException {
    var bytes = new ByteArrayOutputStream();
    bytes.write("PPPBV1".getBytes(StandardCharsets.US_ASCII));
    bytes.write(new byte[] { 8, 69 });
    assertEquals(69, reader.read(bytes.toByteArray(), null).client().getVersion());
    rejects(reader, new byte[] { 1, 2 }, null, "unknown.format");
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
