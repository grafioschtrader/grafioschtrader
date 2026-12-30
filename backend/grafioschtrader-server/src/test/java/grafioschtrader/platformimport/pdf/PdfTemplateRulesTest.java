package grafioschtrader.platformimport.pdf;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platformimport.ImportFieldCatalog;
import grafioschtrader.platformimport.TemplateFinding;
import grafioschtrader.types.ImportKnownOtherFlags;
import grafioschtrader.types.TemplateFormatType;

/** The rules for a PDF template, the published templates and the guide that explains how to write one. */
class PdfTemplateRulesTest {

  static final String TEMPLATE = """
      Datum {datetime|P|N}
      Art {transType|P|N}

      ISIN {isin|P|N}
      Anzahl Preis
      {units|PL|R} {quotation} {cin}
      Gebühr CHF {tc1|SL|N|O}
      Total {cac|P|SL} {ta|SL|N}
      [END]
      templatePurpose=Test
      transType=ACCUMULATE|Kauf
      transType=REDUCE|Verkauf
      dateFormat=dd.MM.yyyy
      overRuleSeparators=All<'|.>
      """;

  private static final Path RESOURCES = Path.of("src/test/resources");

  @Test
  @DisplayName("The template the wrong ones are made of has no finding")
  void correctTemplate() {
    assertThat(findings(TEMPLATE)).isEmpty();
  }

  @ParameterizedTest(name = "{0}: {1} -> {2}")
  @CsvSource(delimiter = ';', quoteCharacter = '"', value = { "END_MISSING; [END]; [ENDE]; ; true",
      "CONFIG_LINE_INVALID; transType=REDUCE|Verkauf; transType=REDUCE; 12; true",
      "CONFIG_LINE_INVALID; dateFormat=dd.MM.yyyy; dateFormat; 13; true",
      "UNKNOWN_TRANSACTION_TYPE; REDUCE|; SELL|; 12; true",
      "UNKNOWN_TRANSACTION_TYPE; REDUCE|; HYPOTHETICAL_SELL|; 12; true",
      "REGEX_INVALID; ISIN {isin; (?:ISIN[) {isin; 4; true", "DATE_FORMAT_INVALID; dd.MM.yyyy; dd.MM.jjjj; 13; true",
      "TIME_FORMAT_INVALID; dateFormat; \"timeFormat=HH:jj\ndateFormat\"; 13; true",
      "ANCHOR_INVALID; {isin|P|N}; {isin|P|X}; 4; true",
      "TRANSACTION_TYPE_FIELD_MISSING; {transType|P|N}; Kauf; ; true",
      "REQUIRED_FIELD_MISSING; {transType|P|N}; {transType|P|N|O}; ; false",
      "REQUIRED_FIELD_MISSING; {ta|SL|N}; 51.00; ; false", "REQUIRED_FIELD_MISSING; {cac|P|SL}; CHF; ; false",
      "REQUIRED_FIELD_MISSING; {datetime|P|N}; {datetime|P|N|O}; ; false",
      "UNKNOWN_FIELD; {isin|P|N}; {isni|P|N}; 4; false",
      "UNKNOWN_FIELD; {isin|P|N}; {percentage|P|N} {isin|P|N}; 4; false",
      "CAPTURING_GROUP; ISIN {isin; (?:(ISIN|Valor)) {isin; 4; false",
      "UNKNOWN_CONFIG_KEY; dateFormat; \"dateFromat=x\ndateFormat\"; 13; false",
      "UNKNOWN_FLAG; dateFormat; \"otherFlagOptions=BOND_QUATION_CORRECTION\ndateFormat\"; 13; false",
      "CALC_ROUNDING_INVALID; dateFormat; \"calcRounding=NaN\ndateFormat\"; 13; false",
      "QUOTATION_DECIMALS_INVALID; dateFormat; \"quotationDecimals=9\ndateFormat\"; 13; false" })
  void errors(String code, String replaced, String replacement, Integer line, boolean leftOut) {
    TemplateConfigurationPDFasTXT configuration = configuration(change(replaced, replacement));
    assertThat(configuration.parseTemplate()).filteredOn(finding -> finding.code().name().equals(code)).singleElement()
        .satisfies(finding -> {
          assertThat(finding.isError()).isTrue();
          assertThat(finding.line()).isEqualTo(line);
        });
    assertThat(configuration.isExecutable()).as("used by an import").isEqualTo(!leftOut);
  }

  @Test
  @DisplayName("A template without any field is left out of the import")
  void noFields() {
    TemplateConfigurationPDFasTXT configuration = configuration(TEMPLATE.replaceAll("\\{.*?}", "x"));
    assertThat(configuration.parseTemplate()).extracting(finding -> finding.code().name()).contains("NO_FIELDS");
    assertThat(configuration.isExecutable()).isFalse();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(delimiter = ';', quoteCharacter = '"', value = { "NO_SECURITY_FIELD; {isin|P|N}; CH0000000000",
      "SINGLE_ANCHOR; {isin|P|N}; {isin|P}", "NUMBER_FORMAT_BY_USER; overRuleSeparators=All<'|.>; ''",
      "PERSONAL_DATA_SUSPECTED; ISIN {; max@example.com {",
      "PERSONAL_DATA_SUSPECTED; ISIN {; CH93 0076 2011 6238 5295 7 {" })
  void warnings(String code, String replaced, String replacement) {
    TemplateConfigurationPDFasTXT configuration = configuration(change(replaced, replacement.replace("''", "")));
    assertThat(configuration.parseTemplate()).singleElement().satisfies(finding -> {
      assertThat(finding.code().name()).isEqualTo(code);
      assertThat(finding.isError()).isFalse();
    });
    assertThat(configuration.isExecutable()).isTrue();
  }

  @Test
  @DisplayName("No published template breaks a rule")
  void publishedTemplates() throws IOException {
    Map<String, List<TemplateFinding>> errors = new java.util.TreeMap<>();
    int count = 0;
    try (var paths = Files.walk(RESOURCES)) {
      for (Path path : paths.filter(p -> p.getFileName().toString().toLowerCase().matches(".*-pdf-.*\\.tmpl"))
          .toList()) {
        count++;
        List<TemplateFinding> found = findings(Files.readString(path)).stream().filter(TemplateFinding::isError)
            .toList();
        if (!found.isEmpty()) {
          errors.put(path.toString(), found);
        }
      }
    }
    assertThat(count).isGreaterThan(40);
    assertThat(errors).isEmpty();
  }

  @Test
  @DisplayName("The guide names every field, configuration key and option")
  void guideIsComplete() throws IOException {
    String guide = guide();
    assertThat(ImportFieldCatalog.fields(TemplateFormatType.PDF))
        .allSatisfy(field -> assertThat(guide).contains("| `" + field + "` |"));
    assertThat(List.of("transType", "dateFormat", "timeFormat", "overRuleSeparators", "otherFlagOptions",
        "ignoreTaxOnDivInt", "calcRounding", "quotationDecimals", "templatePurpose"))
            .allSatisfy(key -> assertThat(guide).containsPattern("### 5\\.\\d+ `" + key + "`"));
    for (ImportKnownOtherFlags flag : ImportKnownOtherFlags.values()) {
      if (flag.name().startsWith("CAN_")) {
        assertThat(guide).contains("| `" + flag.name().substring(4) + "` |");
      }
    }
  }

  @Test
  @DisplayName("The complete examples of the guide read the documents printed with them")
  void guideExamples() throws IOException {
    List<String> buySell = exampleBlocks(1);
    Map<String, Object> buy = read(buySell.get(2), buySell.get(0));
    assertThat(buy).containsEntry("transType", "Kauf").containsEntry("isin", "CH0001752309").containsEntry("units", 3.0)
        .containsEntry("quotation", 904.5).containsEntry("tc1", 30.85).containsEntry("tt1", 2.05)
        .containsEntry("tc2", 1.0).containsEntry("cac", "CHF").containsEntry("ta", 2747.4);
    Map<String, Object> sell = read(buySell.get(2), buySell.get(1));
    assertThat(sell).containsEntry("transType", "Verkauf").containsEntry("isin", "CH0363463438")
        .containsEntry("units", 322.0).containsEntry("quotation", 25.58).containsEntry("ta", 8198.7);
    List<String> dividend = exampleBlocks(2);
    assertThat(read(dividend.get(1), dividend.get(0))).containsEntry("transType", "Dividende")
        .containsEntry("isin", "CH0032912732").containsEntry("units", 34.0).containsEntry("quotation", 1.66)
        .containsEntry("tt1", 19.75).containsEntry("cac", "CHF").containsEntry("ta", 36.69);
    assertThat(findings(exampleBlocks(3).getFirst())).noneMatch(TemplateFinding::isError);
  }

  private static Map<String, Object> read(String template, String document) {
    assertThat(findings(template)).noneMatch(TemplateFinding::isError);
    ParseFormInputPDFasTXT parser = new ParseFormInputPDFasTXT(document,
        ImportTransactionHelperPdf.readTemplates(List.of(template(template)), Locale.GERMAN));
    parser.parseInput();
    assertThat(parser.getChosen()).as(document).isNotNull();
    return parser.getChosen().getRows().getFirst();
  }

  /** The code blocks of an example of the guide. */
  private static List<String> exampleBlocks(int number) throws IOException {
    String guide = guide();
    int start = guide.indexOf("### Example " + number + ":");
    Matcher matcher = Pattern.compile("(?ms)^```\\n(.*?)^```$")
        .matcher(guide.substring(start, guide.indexOf("### Example " + (number + 1) + ":")));
    List<String> blocks = new ArrayList<>();
    while (matcher.find()) {
      blocks.add(matcher.group(1));
    }
    return blocks;
  }

  private static String guide() throws IOException {
    try (var stream = PdfTemplateRulesTest.class.getResourceAsStream("/importtemplate/guide-pdf.md")) {
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static String change(String replaced, String replacement) {
    assertThat(TEMPLATE).contains(replaced);
    return TEMPLATE.replace(replaced, replacement);
  }

  private static List<TemplateFinding> findings(String text) {
    return configuration(text).parseTemplate();
  }

  private static TemplateConfigurationPDFasTXT configuration(String text) {
    return new TemplateConfigurationPDFasTXT(template(text), Locale.GERMAN);
  }

  static ImportTransactionTemplate template(String text) {
    var template = new ImportTransactionTemplate();
    template.setTemplateAsTxt(text);
    template.copyPurposeInTextToFieldPurpose();
    return template;
  }
}
