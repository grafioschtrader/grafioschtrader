package grafioschtrader.ppimport;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.time.*;
import java.util.*;

import org.junit.jupiter.api.*;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.core.io.ClassPathResource;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.types.PpFindingCode;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("Content routing and Ghostfolio export dates")
class GhostfolioReaderTest {
  static ImportDocument read(byte[] bytes, String zone) {
    var messages = new ResourceBundleMessageSource();
    messages.setFallbackToSystemLocale(false);
    messages.setBasename("message/messages");
    messages.setDefaultEncoding("UTF-8");
    var reader = new ImportFileReader(List.of(new GhostfolioReader(JsonMapper.builder().build(), messages)));
    return reader.read(bytes, null, new ImportContext(zone == null ? ZoneOffset.UTC : ZoneId.of(zone), zone != null,
        LocalDate.of(2026, 1, 1), Set.of("EUR", "GBP", "USD", "CHF"), Locale.ENGLISH));
  }

  static byte[] fixture(String name) throws IOException {
    return new ClassPathResource("testdata/ghostfolio/" + name + ".json").getContentAsByteArray();
  }

  @Test
  @DisplayName("Route PP and reject CSV, malformed JSON and unrelated objects")
  void formats() throws IOException {
    assertFalse(read(PpFileReaderTest.fixture(69, "binary.portfolio"), null).data().fundCash());
    for (String input : List.of("Date,Code,DataSource", "{}", "{", "{\"activities\":[]} true"))
      assertThrows(DataViolationException.class, () -> read(input.getBytes(), null));
  }

  @Test
  @DisplayName("UTC midnight is a calendar date and other instants use the uploading zone")
  void zones() throws IOException {
    var bytes = fixture("ghostfolio-dates");
    var zurich = read(bytes, "Europe/Zurich");
    assertEquals(0, zurich.version());
    assertEquals(List.of(3, 3), days(zurich));
    assertEquals(List.of(3, 2), days(read(bytes, "America/New_York")));
    var utc = read(bytes, null);
    assertEquals(List.of(3, 2), days(utc));
    assertEquals(PpFindingCode.ZONE, utc.data().notices().getFirst().code());
    assertTrue(zurich.data().notices().isEmpty());
  }

  private List<Integer> days(ImportDocument doc) {
    return doc.data().bookings().stream().map(b -> b.date().getDayOfMonth()).toList();
  }

  @Test
  @DisplayName("Retain each bad row and count ignored content")
  void rejects() throws IOException {
    var root = JsonMapper.builder().build().readTree(fixture("ghostfolio-basic"));
    var rows = (tools.jackson.databind.node.ArrayNode) root.path("activities");
    var first = (tools.jackson.databind.node.ObjectNode) rows.get(0);
    for (String field : List.of("quantity", "unitPrice", "fee"))
      rows.add(first.deepCopy().put("id", field).put(field, -1));
    rows.add(first.deepCopy().put("id", "currency").put("currency", "USX"));
    rows.add(first.deepCopy().put("id", "missing").put("currency", ""));
    rows.add(first.deepCopy().put("type", "OTHER"));
    rows.add(first.deepCopy().put("type", "FEE").put("quantity", 0).put("fee", 0));
    var data = read(root.toString().getBytes(), null).data();
    assertEquals(List.of("quantity", "unitPrice", "fee", "currency", "missing"),
        data.rejections().stream().map(PpClientData.Rejection::subject).toList());
    assertEquals(3, data.rejections().stream().filter(r -> r.code() == PpFindingCode.GF_NEGATIVE).count());
    assertEquals(Map.of("platforms", 1, "profiledata", 1, "tags", 2, "drafts", 1, "future", 1, "liabilities", 1,
        "unknowntypes", 1, "zerofees", 1), data.ignored());
    assertEquals(2, Integer.parseInt(data.notices().getFirst().subject()));
  }

  @Test
  @DisplayName("Accept a real export from Ghostfolio 3.105.0 when supplied")
  void genuine() throws IOException {
    Assumptions.assumeTrue(new ClassPathResource("testdata/ghostfolio/ghostfolio-export.json").exists(),
        "Awaiting a user export from Ghostfolio 3.105.0");
    var document = read(fixture("ghostfolio-export"), "Europe/Zurich");
    assertEquals("Ghostfolio 3.105.0", document.format());
    assertFalse(document.data().bookings().isEmpty());
    assertTrue(document.data().rejections().isEmpty());
  }
}
