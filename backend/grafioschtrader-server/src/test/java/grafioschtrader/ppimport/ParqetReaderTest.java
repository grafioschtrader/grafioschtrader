package grafioschtrader.ppimport;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.types.PpFindingCode;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("Recognise and parse the Parqet activities export")
class ParqetReaderTest {

  static ImportDocument read(byte[] bytes, String zone) {
    var reader = new ImportFileReader(
        List.of(new GhostfolioReader(JsonMapper.builder().build(), null), new ParqetReader()));
    return reader.read(bytes, null, new ImportContext(zone == null ? ZoneOffset.UTC : ZoneId.of(zone), zone != null,
        LocalDate.of(2026, 1, 1), Set.of("EUR", "USD", "CHF", "GBP"), Locale.ENGLISH));
  }

  static byte[] fixture(String name) throws IOException {
    return new ClassPathResource("testdata/parqet/" + name).getContentAsByteArray();
  }

  @Test
  @DisplayName("Only a semicolon CSV naming type, amount and a date is Parqet; PP still goes to its own reader")
  void recognition() throws IOException {
    var reader = new ParqetReader();
    assertTrue(reader.accepts(fixture("parqet-basic.csv")));
    assertTrue(reader.accepts("﻿DATETIME;TYPE;Amount\n".getBytes(StandardCharsets.UTF_8)));
    assertFalse(reader.accepts("date,type,amount\n".getBytes(StandardCharsets.UTF_8)));
    assertFalse(reader.accepts("date;price;shares;type\n".getBytes(StandardCharsets.UTF_8)));
    assertFalse(reader.accepts("{\"activities\":[]}".getBytes(StandardCharsets.UTF_8)));
    assertFalse(read(PpFileReaderTest.fixture(69, "binary.portfolio"), null).data().fundCash());
    assertThrows(DataViolationException.class, () -> read("Datum;Buchung;Betrag\n".getBytes(), null));
  }

  @Test
  @DisplayName("RFC 4180 quoting spans lines and keeps separators and doubled quotes")
  void quoting() {
    var records = ParqetReader.records("a;b;\r\n1;\"x;\ny \"\"z\"\"\";\n\n2;3");
    assertEquals(List.of(List.of("a", "b"), List.of("1", "x;\ny \"z\""), List.of("2", "3")), records);
  }

  @Test
  @DisplayName("Both decimal notations, with and without thousands separators")
  void numbers() {
    assertEquals(1234.56, ParqetConverter.number("1.234,56"));
    assertEquals(1234.56, ParqetConverter.number("1,234.56"));
    assertEquals(0.5, ParqetConverter.number("0,5"));
    assertEquals(-2.25, ParqetConverter.number("-2.25"));
    assertEquals(0, ParqetConverter.number(""));
    assertThrows(NumberFormatException.class, () -> ParqetConverter.number("abc"));
  }

  @Test
  @DisplayName("A cp1252 file without BOM and a UTF-8 file with BOM read the same holding name")
  void charsets() {
    String csv = "date;type;holding;holdingname;assettype;currency;amount\n2024-01-02;Deposit;h;Bäckerei;Cash;EUR;5\n";
    var utf8 = read(("﻿" + csv).getBytes(StandardCharsets.UTF_8), null).data();
    var cp1252 = read(csv.getBytes(java.nio.charset.Charset.forName("windows-1252")), null).data();
    assertEquals("Bäckerei", utf8.accounts().getFirst().name());
    assertEquals("Bäckerei", cp1252.accounts().getFirst().name());
    assertEquals(ParqetReader.FORMAT, read(csv.getBytes(StandardCharsets.UTF_8), null).format());
  }

  @Test
  @DisplayName("Without a date column the instant is converted in the uploading zone, warning when there is none")
  void datetime() {
    String csv = "datetime;type;holding;assettype;currency;amount\n2024-03-01T23:30:00.000Z;Deposit;h;Cash;EUR;5\n";
    var zurich = read(csv.getBytes(StandardCharsets.UTF_8), "Europe/Zurich").data();
    assertEquals(LocalDateTime.of(2024, 3, 2, 0, 30), zurich.bookings().getFirst().time());
    assertTrue(zurich.notices().isEmpty());
    var utc = read(csv.getBytes(StandardCharsets.UTF_8), null).data();
    assertEquals(LocalDateTime.of(2024, 3, 1, 23, 30), utc.bookings().getFirst().time());
    assertEquals(PpFindingCode.ZONE, utc.notices().getFirst().code());
  }
}
