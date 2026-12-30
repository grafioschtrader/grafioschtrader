package grafioschtrader.platformimport.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platformimport.ImportAmountCheck;
import grafioschtrader.platformimport.ImportAmountCheck.Reason;
import grafioschtrader.platformimport.ImportAmountCheck.Status;
import grafioschtrader.platformimport.pdf.TemplateMatch.Exclusion;
import grafioschtrader.platformimport.pdf.TemplateMatch.Outcome;

/** Which template reads a document, what happens to a bad one, and how the amount is judged. */
class PdfTemplateMatchTest {

  private static final String TEMPLATE = PdfTemplateRulesTest.TEMPLATE;

  private static final String DOCUMENT = """
      Datum 15.03.2024
      Art Kauf
      ISIN CH0038863350
      Anzahl Preis
      10 5.00 CHF
      Gebühr CHF 1.00
      Total CHF 51.02
      """;

  /** Reads the total first, so that the rows of the table end the document. */
  private static final String TABLE_AT_THE_END = """
      Datum {datetime|P|N}
      Art {transType|P|N}
      ISIN {isin|P|N}
      Total {cac|P|SL} {ta|SL|N}
      Anzahl Preis
      {units|PL|R} {quotation} {cin}
      [END]
      templatePurpose=Test
      transType=ACCUMULATE|Kauf
      dateFormat=dd.MM.yyyy
      overRuleSeparators=All<'|.>
      """;

  @ParameterizedTest(name = "valid since {0} and {1}: {2}")
  @CsvSource({ "2020-01-01, 2024-01-01, 2", "2024-01-01, 2020-01-01, 1", "2020-01-01, 2024-03-15, 2",
      "2020-01-01, 2024-03-16, 1", "2024-01-01, 2024-01-01, 1", ", 2020-01-01, 2", "2025-01-01, 2025-02-01," })
  @DisplayName("Among several matching templates the latest valid one wins, with the same date the lower ID")
  void selection(LocalDate first, LocalDate second, Integer winner) {
    ParseFormInputPDFasTXT parser = parse(DOCUMENT, stored(2, second, TEMPLATE), stored(1, first, TEMPLATE));
    if (winner == null) {
      assertThat(parser.getChosen()).isNull();
      assertThat(parser.isNoTemplateValidAtDate()).isTrue();
    } else {
      assertThat(parser.getChosen().getTemplate().getId()).isEqualTo(winner);
    }
  }

  @Test
  @DisplayName("A single matching template wins although it becomes valid later")
  void singleTemplate() {
    ParseFormInputPDFasTXT parser = parse(DOCUMENT, stored(1, LocalDate.of(2030, 1, 1), TEMPLATE),
        stored(2, null, TEMPLATE.replace("Datum", "Date")));
    assertThat(parser.getChosen().getTemplate().getId()).isEqualTo(1);
  }

  @Test
  @DisplayName("A template that finds no transaction type leaves the document to the other one")
  void missingTransactionType() {
    ParseFormInputPDFasTXT parser = parse(DOCUMENT,
        stored(1, LocalDate.of(2024, 1, 1), TEMPLATE.replace("Art {transType|P|N}", "Typ {transType|P|N|O}")),
        stored(2, null, TEMPLATE));
    assertThat(parser.getChosen().getTemplate().getId()).isEqualTo(2);
    assertThat(parser.getMatches().getFirst().getExclusion()).isEqualTo(Exclusion.NO_TRANSACTION_TYPE);
  }

  @Test
  @DisplayName("Templates that cannot be used are left out and named, the others go on working")
  void brokenTemplates() {
    List<Integer> skipped = new ArrayList<>();
    var templates = List.of(stored(1, null, TEMPLATE.replaceAll("\\{.*?}", "x")),
        stored(2, null, TEMPLATE.replace("dateFormat", "timeFormat=HH:jj\ndateFormat")), stored(3, null, TEMPLATE));
    var parser = new ParseFormInputPDFasTXT(DOCUMENT,
        ImportTransactionHelperPdf.readTemplates(templates, Locale.GERMAN, template -> skipped.add(template.getId())));
    assertThat(parser.parseInput()).hasSize(1);
    assertThat(skipped).containsExactly(1, 2);
  }

  @Test
  @DisplayName("A failed match names the last field, the missing one and its line in the template with blank lines")
  void haltingPoint() {
    TemplateMatch match = parse(DOCUMENT.replace("ISIN ", "ISIN: "), stored(1, null, TEMPLATE)).getMatches().getFirst();
    assertThat(match.getOutcome()).isEqualTo(Outcome.NOT_MATCHING);
    assertThat(match.getLastMatchingField()).isEqualTo("transType");
    assertThat(match.getNextField()).isEqualTo("isin");
    assertThat(match.getNextFieldLine()).isEqualTo(4);
  }

  @Test
  @DisplayName("A slow template is given up, the others keep their time; without enough time nothing is chosen")
  void timeLimit() {
    String document = "a".repeat(80) + "\n" + DOCUMENT;
    String slow = TEMPLATE.replace("Datum {", "(?:a*a*a*a*a*a*b) {");
    ParseFormInputPDFasTXT parser = parseWithClock(document, stored(1, null, slow), stored(2, null, TEMPLATE));
    assertThat(parser.getMatches()).extracting(TemplateMatch::getOutcome).containsExactly(Outcome.TOO_SLOW,
        Outcome.MATCHES);
    assertThat(parser.getChosen().getTemplate().getId()).isEqualTo(2);

    var templates = new ArrayList<>(List.of(stored(1, null, TEMPLATE)));
    for (int id = 2; id <= 8; id++) {
      templates.add(stored(id, null, slow));
    }
    parser = parseWithClock(document, templates.toArray(ImportTransactionTemplate[]::new));
    assertThat(parser.getMatches().getFirst().getOutcome()).isEqualTo(Outcome.MATCHES);
    assertThat(parser.isIncomplete()).isTrue();
    assertThat(parser.getChosen()).isNull();
  }

  @ParameterizedTest(name = "calcRounding {0}: {1}")
  @CsvSource({ "0.05, WITHIN_ROUNDING", "0.02, WITHIN_ROUNDING", "0.01, DIFFERENT", ", DIFFERENT",
      "'0.05,CHF=0.01', DIFFERENT" })
  void amountWithRounding(String calcRounding, Status status) {
    String template = calcRounding == null ? TEMPLATE : TEMPLATE + "calcRounding=" + calcRounding + "\n";
    ImportAmountCheck check = amount(DOCUMENT, template);
    assertThat(check.status()).isEqualTo(status);
    assertThat(check.calculatedAmount()).isCloseTo(-51.0, within(1e-9));
    assertThat(check.difference()).isCloseTo(0.02, within(1e-9));
  }

  @Test
  @DisplayName("Without total or quantity there is no amount, with a printed quantity there is")
  void notCalculable() {
    assertThat(amount(DOCUMENT, TEMPLATE.replace("{ta|SL|N}", "51.02")).reason()).isEqualTo(Reason.TOTAL_MISSING);

    String dividend = """
        Datum {datetime|P|N}
        Ex {exdiv|P|N}
        Art {transType|P|N}
        ISIN {isin|P|N}
        Bestand {units|P|N|O}
        Betrag {quotation|P|SL} {cin|SL|N}
        Total {cac|P|SL} {ta|SL|N}
        [END]
        templatePurpose=Test
        transType=DIVIDEND|Dividende
        dateFormat=dd.MM.yyyy
        overRuleSeparators=All<'|.>
        otherFlagOptions=DIVIDEND_UNITS_FROM_HOLDINGS
        """;
    String document = """
        Datum 15.03.2024
        Ex 10.03.2024
        Art Dividende
        ISIN CH0038863350
        Bestand 20
        Betrag 2.50 CHF
        Total CHF 50.00
        """;
    assertThat(amount(document, dividend).status()).isEqualTo(Status.MATCHES);
    ImportAmountCheck withoutUnits = amount(document.replace("Bestand 20\n", ""), dividend);
    assertThat(withoutUnits)
        .isEqualTo(new ImportAmountCheck(Status.NOT_CALCULABLE, Reason.UNITS_FROM_HOLDINGS, null, null));
  }

  @Test
  @DisplayName("The rows of a table at the end of a document are summed up, its total is not")
  void tableAtTheEnd() {
    String document = """
        Datum 15.03.2024
        Art Kauf
        ISIN CH0038863350
        Total CHF 110.00
        Anzahl Preis
        10 5.00 CHF
        10 6.00 CHF
        """;
    ParseFormInputPDFasTXT parser = parse(document, stored(1, null, TABLE_AT_THE_END));
    ImportTransactionPos position = ImportTransactionPos
        .createFromPdfText(parser.getChosen().getImportPropertiesList());
    assertThat(position.getUnits()).isEqualTo(20);
    assertThat(position.getQuotation()).isCloseTo(5.5, within(1e-9));
    assertThat(ImportAmountCheck.of(position).status()).isEqualTo(Status.MATCHES);
  }

  @ParameterizedTest(name = "{0} as {1} for a user with {2}")
  @CsvSource({ "24. Februar 2025, d. MMMM yyyy, de-CH, 2025-02-24T00:00",
      "2. Juni 2026, d. MMMM yyyy, de-CH, 2026-06-02T00:00", "2. März 2026, d. MMMM yyyy, en, 2026-03-02T00:00",
      "13 May 2019, dd MMM yyyy, de, 2019-05-13T00:00", "13-Okt-2019, dd-MMM-yyyy, en, 2019-10-13T00:00",
      "3/7/24, d/M/yy, de, 2024-07-03T00:00", "15.03.2024 9:31, dd.MM.yyyy H:mm, de, 2024-03-15T09:31",
      "13-May-2019 02:05:09 PM, dd-MMM-yyyy hh:mm:ss a, de, 2019-05-13T14:05:09",
      "2. of June 2026, d. 'of' MMMM yyyy, en, 2026-06-02T00:00", "2. Juni 2026, dd. MMMM yyyy, de,",
      "15x03x2024, dd.MM.yyyy, de," })
  @DisplayName("Dates are read with one or two digits and with month names of the user or the other language")
  void dateFormats(String printed, String dateFormat, Locale locale, LocalDateTime expected) {
    var parser = new ParseFormInputPDFasTXT(DOCUMENT.replace("15.03.2024", printed), ImportTransactionHelperPdf
        .readTemplates(List.of(stored(1, null, TEMPLATE.replace("dd.MM.yyyy", dateFormat))), locale));
    parser.parseInput();
    assertThat(parser.getChosen() == null ? null : parser.getChosen().getDatetime()).isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({ "Total CHF 51.02 Zu Ihren Lasten, 51.02", "Total CHF 51.02, 51.02", "Total in CHF 51.02," })
  @DisplayName("A field located only by the line counts the words before it, not those after it")
  void positionInLine(String line, Double total) {
    TemplateMatch chosen = parse(DOCUMENT.replace("Total CHF 51.02", line),
        stored(1, null, TEMPLATE.replace("{ta|SL|N}", "{ta|SL}"))).getChosen();
    assertThat(chosen == null ? null : chosen.getRows().getFirst().get("ta")).isEqualTo(total);
  }

  private static ImportAmountCheck amount(String document, String template) {
    return ImportAmountCheck.of(ImportTransactionPos
        .createFromPdfText(parse(document, stored(1, null, template)).getChosen().getImportPropertiesList()));
  }

  private static ParseFormInputPDFasTXT parse(String document, ImportTransactionTemplate... templates) {
    var parser = new ParseFormInputPDFasTXT(document,
        ImportTransactionHelperPdf.readTemplates(List.of(templates), Locale.GERMAN));
    parser.parseInput();
    return parser;
  }

  /** Every look at the clock takes a millisecond, so the result does not depend on the speed of the computer. */
  private static ParseFormInputPDFasTXT parseWithClock(String document, ImportTransactionTemplate... templates) {
    AtomicLong now = new AtomicLong();
    var limit = new MatchTimeLimit(Duration.ofSeconds(5), Duration.ofSeconds(1), () -> now.addAndGet(1_000_000));
    var parser = new ParseFormInputPDFasTXT(document,
        ImportTransactionHelperPdf.readTemplates(List.of(templates), Locale.GERMAN), limit);
    parser.parseInput();
    return parser;
  }

  private static ImportTransactionTemplate stored(Integer id, LocalDate validSince, String text) {
    ImportTransactionTemplate template = PdfTemplateRulesTest.template(text);
    template.setIdTransactionImportTemplate(id);
    template.setValidSince(validSince);
    return template;
  }
}
