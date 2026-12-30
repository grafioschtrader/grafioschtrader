package grafioschtrader.platform.degiro;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockMultipartFile;

import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafioschtrader.entities.ImportTransactionHead;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platform.CsvTransactionReader;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.csv.CsvBookingKind;
import grafioschtrader.platformimport.csv.CsvRecords;
import grafioschtrader.platformimport.csv.ImportTransactionHelperCsv;
import grafioschtrader.platformimport.csv.TemplateConfigurationAndStateCsv;
import grafioschtrader.types.ImportKnownOtherFlags;
import grafioschtrader.types.TemplateCategory;
import grafioschtrader.types.TemplateFormatType;
import grafioschtrader.types.TransactionType;

/**
 * Evaluates invented DEGIRO account statements. The expected amounts were calculated by hand from the lines of the
 * file. Runs without a Spring context or database.
 */
@DisplayName("DEGIRO account statement")
class DegiroAccountImportTest {

  private static final String DIR = "testdata/degiro/";
  private static final String HEADER = """
      Datum,Uhrze,Valutadatum,Produkt,ISIN,Beschreibung,FX,Änderung,,Saldo,,Order-ID
      """;
  private static final double EXACT = 1e-9;

  // Statement until 2021
  // ----------------------------------------------------------------------------

  @Test
  void ordersContainExchangeAndFees() throws IOException {
    List<DegiroBooking> bookings = evaluate(read("account_until_2021_de.csv"));

    DegiroBooking chf = only(bookings, CsvBookingKind.BUY, "CH0038863350");
    assertTrade(chf, 1007.50, null, 2.50, "CHF");

    DegiroBooking usd = only(bookings, CsvBookingKind.BUY, "US0378331005");
    assertThat(usd.properties()).extracting(ImportProperties::getUnits).containsExactly(3.0, 2.0);
    assertThat(usd.properties()).extracting(ImportProperties::getQuotation).containsExactly(120.125, 120.25);
    assertThat(usd.properties().getLast().getTa()).isNull();
    assertTrade(usd, 532.77, 532.22 / 600.88, 0.55 * 600.88 / 532.22, "CHF");
    assertThat(usd.lead().time()).isEqualTo(LocalDateTime.of(2021, 1, 6, 15, 31));

    assertTrade(only(bookings, CsvBookingKind.BUY, "DE0007164600"), 458.86, 1.083, 4 / 1.083, "CHF");
    assertTrade(only(bookings, CsvBookingKind.SELL, "US0378331005"), 584.45, 0.9, 0.55 / 0.9, "CHF");
  }

  @Test
  @DisplayName("GT calculates the booked amount from units, price, fee and exchange rate")
  void positionReproducesBookedAmount() throws IOException {
    for (String file : List.of("account_until_2021_de.csv", "account_from_2022_de.csv")) {
      List<DegiroBooking> trades = evaluate(read(file)).stream()
          .filter(b -> b.kind() == CsvBookingKind.BUY || b.kind() == CsvBookingKind.SELL).toList();
      assertThat(trades).isNotEmpty();
      for (DegiroBooking trade : trades) {
        ImportTransactionPos position = ImportTransactionPos.createFromImportPropertiesSecuritySuccess(1, file, 1, 1,
            trade.properties());
        position.calcDiffCashaccountAmountWhenPossible();
        assertThat(position.getDiffCashaccountAmount()).as(trade.lead().text()).isCloseTo(0.0, within(0.01));
      }
    }
  }

  @Test
  void dividendsIncludeCancellationsAndLaterTaxCorrections() throws IOException {
    List<DegiroBooking> bookings = evaluate(read("account_until_2021_de.csv"));

    ImportProperties apple = only(bookings, CsvBookingKind.DIVIDEND, "US0378331005").properties().getFirst();
    assertThat(apple.getTa()).isEqualTo(4.35);
    assertThat(apple.getTt1()).isEqualTo(0.75);
    assertThat(apple.getSf1()).isEqualTo("2021-02-11");
    assertThat(apple.getDatetime()).isEqualTo(LocalDateTime.of(2021, 2, 12, 7, 40));

    ImportProperties repayment = only(bookings, CsvBookingKind.CAPITAL_REPAYMENT, "CH0038863350").properties()
        .getFirst();
    assertThat(repayment.getTa()).isEqualTo(20.0);
    assertThat(repayment.getKnownOtherFlags()).contains(ImportKnownOtherFlags.CAN_NO_TAX_ON_DIVIDEND_INTEREST,
        ImportKnownOtherFlags.DIVIDEND_UNITS_BY_VALUE_DATE);

    ImportProperties taxable = only(bookings, CsvBookingKind.DIVIDEND, "CH0038863350").properties().getFirst();
    assertThat(taxable.getTa()).isEqualTo(17.87);
    assertThat(taxable.getTt1()).isEqualTo(9.63);
    assertThat(taxable.getKnownOtherFlags()).containsOnly(ImportKnownOtherFlags.DIVIDEND_UNITS_BY_VALUE_DATE);
  }

  @Test
  void bookingsWithoutSecurity() throws IOException {
    List<DegiroBooking> bookings = evaluate(read("account_until_2021_de.csv"));

    assertThat(amounts(bookings, CsvBookingKind.FEE)).containsExactly(12.5);
    assertThat(amounts(bookings, CsvBookingKind.INTEREST)).containsExactly(0.03, -0.02);
    assertThat(amounts(bookings, CsvBookingKind.DEPOSIT)).containsExactly(10000.0);
    assertThat(amounts(bookings, CsvBookingKind.WITHDRAWAL)).containsExactly(1000.0);
    assertTransfer(ofKind(bookings, CsvBookingKind.FX).getFirst(), 13.55, "CHF", 12.5, "EUR");
    assertThat(bookings.stream().filter(DegiroBooking::isFailed)).hasSize(2).allSatisfy(b -> {
      assertThat(b.kind()).isEqualTo(CsvBookingKind.MANUAL);
      assertThat(b.messageKey()).isEqualTo("gt.import.degiro.manual");
    }).extracting(b -> b.openAmount().getValue()).containsExactly(42000L, -42000L);
    assertThat(bookings).hasSize(15);
  }

  // Statement from 2022
  // ----------------------------------------------------------------------------

  @Test
  void decimalCommaContinuationAndMinorUnit() throws IOException {
    List<DegiroBooking> bookings = evaluate(read("account_from_2022_de.csv"));

    DegiroBooking usd = only(bookings, CsvBookingKind.BUY, "US5949181045");
    assertThat(usd.lead().order()).isEqualTo("55555555-0000-4000-8000-000000000005");
    assertThat(usd.properties().getFirst().getQuotation()).isEqualTo(330.5);
    assertTrade(usd, 1759.42, 1756.42 / 1983, 3 * 1983 / 1756.42, "EUR");

    DegiroBooking pence = only(bookings, CsvBookingKind.BUY, "GB0002374006");
    assertThat(pence.properties().getFirst().getQuotation()).isCloseTo(36.505, within(EXACT));
    assertThat(pence.properties().getFirst().getCin()).isEqualTo("GBP");
    assertTrade(pence, 442.49, 437.19 / 365.05, 5.3 * 365.05 / 437.19, "EUR");
  }

  @Test
  void sweepsCancelOutAndTwoExchangesOfOneMinuteArePaired() throws IOException {
    List<DegiroBooking> bookings = evaluate(read("account_from_2022_de.csv"));

    List<DegiroBooking> sweeps = ofKind(bookings, CsvBookingKind.SWEEP);
    assertThat(sweeps).hasSize(3);
    assertThat(sweeps.subList(0, 2)).allSatisfy(b -> {
      assertThat(b.isFailed()).isFalse();
      assertThat(b.properties()).isEmpty();
    });
    assertThat(sweeps.getLast().messageKey()).isEqualTo("gt.import.degiro.counterpart");
    assertThat(sweeps.getLast().openAmount().getValue()).isEqualTo(-637L);

    List<DegiroBooking> exchanges = ofKind(bookings, CsvBookingKind.FX);
    assertThat(exchanges).hasSize(2);
    assertTransfer(exchanges.getFirst(), 3.16, "USD", 2.88, "EUR");
    assertTransfer(exchanges.getLast(), 2.93, "GBP", 3.49, "EUR");
  }

  // Failures
  // ----------------------------------------------------------------------------

  @Test
  void unexplainedBalanceUnknownTextAndOptionAreReported() throws IOException {
    List<DegiroBooking> bookings = evaluate(HEADER
        + """
            05-01-2021,09:00,05-01-2021,DAX C13000,DE000C0000A1,Kauf 1 zu je 3.5 EUR (DE000C0000A1),,EUR,-350.00,EUR,650.30,x
            04-01-2021,09:00,04-01-2021,,,Neuer Text,,EUR,-5.00,EUR,1000.30,
            03-01-2021,09:00,03-01-2021,,,Einzahlung,,EUR,5.00,EUR,1005.30,
            02-01-2021,09:00,02-01-2021,,,Einzahlung,,EUR,1000.00,EUR,1000.00,
            """);
    // The deposit of 5.00 is booked, the 0.30 it does not explain is reported next to it
    assertThat(amounts(bookings, CsvBookingKind.DEPOSIT)).containsExactly(1000.0, 5.0);
    assertThat(bookings.stream().filter(DegiroBooking::isFailed)).extracting(DegiroBooking::messageKey)
        .containsExactly("gt.import.degiro.balance.jump", "gt.import.degiro.unknown.text", "gt.import.degiro.order");
    assertThat(bookings.stream().filter(DegiroBooking::isFailed)).extracting(b -> b.openAmount().getValue())
        .containsExactly(30L, -500L, -35000L);
    assertThat(bookings.stream().filter(DegiroBooking::isFailed)).extracting(b -> b.lead().line()).containsExactly(4, 3,
        2);
  }

  @Test
  void isolatedTaxIsReported() throws IOException {
    DegiroBooking booking = evaluate(HEADER + """
        04-01-2021,06:30,03-02-2020,APPLE,US0378331005,Korrektur US-Quellensteuer,,USD,1.20,USD,1.20,
        """).getFirst();
    assertThat(booking.messageKey()).isEqualTo("gt.import.degiro.dividend");
    assertThat(booking.messageArg()).isEqualTo("2020-02-03");
    assertThat(booking.openAmount().getValue()).isEqualTo(120L);
  }

  @Test
  @DisplayName("Exchanges whose neighbours do not fit the printed rate are not paired by guess")
  void mixedUpExchangesAreReported() throws IOException {
    List<DegiroBooking> bookings = evaluate(HEADER + """
        11-03-2021,07:05,11-03-2021,,,Währungswechsel (Einbuchung),,EUR,2.88,EUR,6.37,
        11-03-2021,07:05,11-03-2021,,,Währungswechsel (Ausbuchung),0.8400,GBP,-2.93,GBP,-2.93,
        11-03-2021,07:05,11-03-2021,,,Währungswechsel (Einbuchung),,EUR,3.49,EUR,3.49,
        11-03-2021,07:05,11-03-2021,,,Währungswechsel (Ausbuchung),1.0990,USD,-3.16,USD,-3.16,
        """);
    assertThat(bookings).hasSize(4)
        .allSatisfy(b -> assertThat(b.messageKey()).isEqualTo("gt.import.degiro.counterpart"));
  }

  @Test
  void reorderedFileIsRejected() throws IOException {
    List<String> lines = new ArrayList<>(Arrays.asList(read("account_until_2021_de.csv").split("\n")));
    Collections.reverse(lines.subList(1, lines.size()));
    assertRejected(String.join("\n", lines), "gt.import.degiro.balance");
  }

  @Test
  void mixedNumberFormatIsRejected() {
    assertRejected(HEADER + """
        04-01-2021,09:00,04-01-2021,,,Einzahlung,,EUR,"5,00",EUR,"1.005,00",
        02-01-2021,09:00,02-01-2021,,,Einzahlung,,EUR,1000.00,EUR,1000.00,
        """, "gt.import.degiro.number.format");
  }

  @Test
  void brokenStructureIsRejected() {
    String deposit = "02-01-2021,09:00,02-01-2021,,,Einzahlung,,EUR,1000.00,EUR,1000.00,";
    assertRejected(HEADER + deposit + ",extra\n", "gt.import.column.missmatch");
    assertRejected(HEADER + deposit + "\"\n" + deposit + "\n", "gt.import.column.missmatch");
    assertRejected(HEADER + ",,,,Fortsetzung,,,,,,,\n", "gt.import.column.missmatch");
    assertRejected(HEADER.replace("Valutadatum", "Datum") + deposit + "\n", "gt.import.column.missmatch");
  }

  // Template
  // ----------------------------------------------------------------------------

  @Test
  void templateIsValidAndTheLongestTextWins() throws IOException {
    TemplateConfigurationAndStateCsv template = template(templateText());
    template.parseTemplateAndThrowError(true);
    assertThat(template.getBookingKind("Dividende")).isEqualTo(CsvBookingKind.DIVIDEND);
    assertThat(template.getBookingKind("dividendensteuer")).isEqualTo(CsvBookingKind.DIVIDEND_TAX);
    assertThat(template.getBookingKind("Auszahlung von  Ihrem Geldkonto bei der flatex Bank: 3 EUR"))
        .isEqualTo(CsvBookingKind.SWEEP);
    assertThat(template.getBookingKind("Dividend")).isNull();
  }

  @Test
  void templateWithWrongBookingTextsIsRejected() throws IOException {
    for (String wrong : List.of("bookingText=FEE|KAUF", "bookingText=TIP|Trinkgeld", "bookingText=FEE|",
        "bookingText=FEE")) {
      assertThatThrownBy(() -> template(templateText() + wrong + "\n").parseTemplateAndThrowError(true)).as(wrong)
          .isInstanceOfSatisfying(DataViolationException.class, e -> assertThat(e.getDataViolation()).singleElement()
              .satisfies(v -> assertThat(v.getMessageKey()).isEqualTo("gt.imptemplate.bookingtext")));
    }
  }

  @Test
  void transactionsAreReadWithTheirOwnRules() throws IOException {
    TemplateConfigurationAndStateCsv template = template("""
        date=Datum
        time=Uhrzeit
        units=Anzahl
        cex=Wechselkurs
        ta=Gesamt
        order=Order-ID
        [END]
        templatePurpose=Kauf und Verkauf
        templateId=1
        transType=ACCUMULATE|Buy
        transType=REDUCE|Sell
        dateFormat=dd.MM.yyyy
        timeFormat=H:mm
        delimiterField=;
        """);
    template.parseTemplateAndThrowError(true);
    assertThat(template.isValidTemplateForForm("Datum;Uhrzeit;Anzahl;Wechselkurs;Gesamt;Order-ID")).isTrue();
    var importer = new DegiroTransactionImportCSV(new ImportTransactionHead(),
        new MockMultipartFile("file", "Transactions.csv", "text/csv", new byte[0]), List.of());
    var converter = CsvTransactionReader.createConverter(template);
    ImportProperties sale = importer
        .parseDataLine(2, new String[] { "15.03.2024", "9:31", "-5", "2", "100", "" }, template, converter)
        .properties();
    assertThat(sale.getTransactionType()).isEqualTo(TransactionType.REDUCE);
    assertThat(sale.getCex()).isEqualTo(2.002);
    ImportProperties buy = importer
        .parseDataLine(3, new String[] { "15.03.2024", "9:31", "5", "", "-100", "a1" }, template, converter)
        .properties();
    assertThat(buy.getTransactionType()).isEqualTo(TransactionType.ACCUMULATE);
    assertThat(buy.getOrder()).isEqualTo("a1");
    // A wrong number or an empty line does not end the import
    assertThat(importer.parseDataLine(4, new String[] { "15.03.2024", "9:31", "x", "", "1", "" }, template, converter)
        .failedProperty()).isEqualTo("units");
    assertThat(importer.parseDataLine(5, new String[] { "" }, template, converter).isEmpty()).isTrue();
  }

  // Helpers
  // ----------------------------------------------------------------------------

  private static List<DegiroBooking> evaluate(String csv) throws IOException {
    TemplateConfigurationAndStateCsv template = ImportTransactionHelperCsv
        .readTemplates(List.of(importTemplate(templateText())), Locale.GERMAN).keySet().iterator().next();
    var importer = new DegiroAccountImportCSV(new ImportTransactionHead(),
        new MockMultipartFile("file", "Account.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)), List.of());
    int headerEnd = csv.indexOf('\n');
    String[] header = importer.adaptHeader(importer.splitLine(csv.substring(0, headerEnd), ","));
    assertThat(template.isValidTemplateForForm(header)).isTrue();
    return DegiroAccountEvaluator
        .evaluate(
            DegiroStatement.read(CsvRecords.parse(csv.substring(headerEnd + 1), ',', false).stream()
                .map(r -> new CsvRecords.CsvRecord(r.line() + 1, r.fields())).toList(), header.length, template),
            template);
  }

  private static void assertRejected(String csv, String messageKey) {
    assertThatThrownBy(() -> evaluate(csv)).isInstanceOfSatisfying(GeneralNotTranslatedWithArgumentsException.class,
        e -> assertThat(e.getMessageKey()).isEqualTo(messageKey));
  }

  private static void assertTrade(DegiroBooking booking, double total, Double rate, double fee, String currency) {
    ImportProperties first = booking.properties().getFirst();
    assertThat(first.getTa()).isEqualTo(total);
    if (rate == null) {
      assertThat(first.getCex()).isNull();
    } else {
      assertThat(first.getCex()).isCloseTo(rate, within(EXACT));
    }
    assertThat(first.getTc1()).isCloseTo(fee, within(EXACT));
    assertThat(first.getCac()).isEqualTo(currency);
    assertThat(first.getCct()).isNull();
  }

  private static void assertTransfer(DegiroBooking booking, double withdrawal, String from, double deposit, String to) {
    assertThat(booking.properties()).extracting(ImportProperties::getTa).containsExactly(withdrawal, deposit);
    assertThat(booking.properties()).extracting(ImportProperties::getCac).containsExactly(from, to);
    assertThat(booking.properties())
        .allSatisfy(ip -> assertThat(ip.getCex()).isCloseTo(deposit / withdrawal, within(EXACT)));
  }

  private static List<DegiroBooking> ofKind(List<DegiroBooking> bookings, CsvBookingKind kind) {
    return bookings.stream().filter(b -> b.kind() == kind).toList();
  }

  private static List<Double> amounts(List<DegiroBooking> bookings, CsvBookingKind kind) {
    return ofKind(bookings, kind).stream().flatMap(b -> b.properties().stream()).map(ImportProperties::getTa).toList();
  }

  private static DegiroBooking only(List<DegiroBooking> bookings, CsvBookingKind kind, String isin) {
    List<DegiroBooking> found = ofKind(bookings, kind).stream().filter(b -> b.lead().isin().equals(isin)).toList();
    assertThat(found).hasSize(1);
    return found.getFirst();
  }

  private static TemplateConfigurationAndStateCsv template(String text) {
    return new TemplateConfigurationAndStateCsv(importTemplate(text), Locale.GERMAN, List.of());
  }

  private static ImportTransactionTemplate importTemplate(String text) {
    var template = new ImportTransactionTemplate(TemplateCategory.CSV_BASE, TemplateFormatType.CSV, "de");
    template.setValidSince(LocalDate.of(2017, 1, 1));
    template.setTemplateAsTxt(text);
    return template;
  }

  private static String templateText() throws IOException {
    return read("csv_base-CSV-20170101-de.tmpl");
  }

  private static String read(String file) throws IOException {
    return new ClassPathResource(DIR + file).getContentAsString(StandardCharsets.UTF_8);
  }
}
