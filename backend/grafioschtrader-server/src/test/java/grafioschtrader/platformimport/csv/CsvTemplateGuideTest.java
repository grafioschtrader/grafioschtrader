package grafioschtrader.platformimport.csv;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platform.CsvTransactionReader;
import grafioschtrader.platformimport.ImportAmountCheck;
import grafioschtrader.platformimport.ImportFieldCatalog;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.TemplateFinding;
import grafioschtrader.types.ImportKnownOtherFlags;
import grafioschtrader.types.TemplateFormatType;
import grafioschtrader.types.TransactionType;

/** The guide that explains how a CSV template is written, and the rules its example obeys. */
class CsvTemplateGuideTest {

  @Test
  @DisplayName("The guide names every field, configuration key, option and transaction type")
  void guideIsComplete() throws IOException {
    String guide = guide();
    assertThat(ImportFieldCatalog.fields(TemplateFormatType.CSV))
        .allSatisfy(field -> assertThat(guide).contains("| `" + field + "` |"));
    assertThat(List.of("templateId", "delimiterField", "dateFormat", "timeFormat", "transType", "overRuleSeparators",
        "bond", "ignoreLineByFieldValue", "otherFlagOptions", "ignoreTaxOnDivInt", "calcRounding", "quotationDecimals",
        "templatePurpose")).allSatisfy(key -> assertThat(guide).containsPattern("### 4\\.\\d+ `" + key + "`"));
    for (ImportKnownOtherFlags flag : ImportKnownOtherFlags.values()) {
      if (flag.name().startsWith("CAN_")) {
        assertThat(guide).contains("| `" + flag.name().substring(4) + "` |");
      }
    }
    assertThat(List.of(TransactionType.ACCUMULATE, TransactionType.REDUCE, TransactionType.DIVIDEND,
        TransactionType.FINANCE_COST, TransactionType.DEPOSIT, TransactionType.WITHDRAWAL,
        TransactionType.INTEREST_CASHACCOUNT, TransactionType.FEE))
            .allSatisfy(type -> assertThat(guide).contains("| `" + type.name() + "` |"));
  }

  @Test
  @DisplayName("The template of the example makes of its file what the guide says")
  void guideExample() throws IOException {
    List<String> blocks = blocks(guide().substring(guide().indexOf("## 7  Example")));
    assertThat(findings(blocks.get(1))).isEmpty();
    Read read = read(blocks.get(1), blocks.get(0));
    assertThat(read.failed).isEmpty();
    assertThat(read.ignored).containsExactly(6);
    assertThat(read.transactions).hasSize(3);

    ImportTransactionPos buy = ImportTransactionPos.createFromImportPropertiesSecurity(read.transactions.get(0));
    assertThat(buy.getUnits()).isEqualTo(15);
    assertThat(ImportAmountCheck.of(buy).status()).isEqualTo(ImportAmountCheck.Status.MATCHES);
    assertThat(Math.abs(ImportAmountCheck.of(buy).calculatedAmount())).isEqualTo(3767.85);
    ImportTransactionPos dividend = ImportTransactionPos.createFromImportPropertiesSecurity(read.transactions.get(1));
    assertThat(ImportAmountCheck.of(dividend).status()).isEqualTo(ImportAmountCheck.Status.MATCHES);
    assertThat(ImportAmountCheck.of(dividend).calculatedAmount()).isEqualTo(92.62);
    assertThat(read.transactions.get(2).getFirst().getTransactionType()).isEqualTo(TransactionType.FEE);
  }

  @Test
  @DisplayName("A price in percent and a pattern for leaving out lines work as the guide says")
  void bondAndPattern() throws IOException {
    String template = """
        datetime=Date
        transType=Kind
        isin=ISIN
        units=Units
        quotation=Price
        ta=Total
        cac=Currency
        sf1=State
        [END]
        templatePurpose=Test
        templateId=1
        delimiterField=,
        dateFormat=yyyy-MM-dd
        transType=ACCUMULATE|Buy
        overRuleSeparators=All<|.>
        bond=quotation|%
        ignoreLineByFieldValue=sf1||(?:Cancelled|Pending)
        """;
    Read read = read(template, """
        Date,Kind,ISIN,Units,Price,Total,Currency,State
        2024-01-02,Buy,CH0012032048,5000,98.5%,-4925,CHF,Done
        2024-01-03,Buy,CH0012032048,5000,98.5%,-4925,CHF,Pending
        2024-01-04,Buy,CH0012032048,5000,98.5%,-4925,CHF,Cancelled by user
        """);
    assertThat(read.ignored).containsExactly(3);
    assertThat(read.transactions).hasSize(2);
    ImportTransactionPos buy = ImportTransactionPos.createFromImportPropertiesSecurity(read.transactions.getFirst());
    assertThat(ImportAmountCheck.of(buy).status()).isEqualTo(ImportAmountCheck.Status.MATCHES);
  }

  @ParameterizedTest(name = "{0}: {1}")
  @CsvSource(delimiter = ';', value = { "CSV_ID_MISSING; templateId=1;", "DELIMITER_MISSING; delimiterField=,;",
      "CONFIG_LINE_INVALID; templateId=1; templateId=one", "CONFIG_LINE_INVALID; templateId=1; bond=quotation",
      "REGEX_INVALID; templateId=1; ignoreLineByFieldValue=ta||(", "UNKNOWN_FIELD; ta=Total; total=Total" })
  @DisplayName("A wrong template names the rule it breaks")
  void wrongTemplates(String code, String replaced, String replacement) {
    String template = """
        datetime=Date
        ta=Total
        cac=Currency
        [END]
        templatePurpose=Test
        templateId=1
        delimiterField=,
        dateFormat=yyyy-MM-dd
        transType=FEE|Fee
        overRuleSeparators=All<|.>
        """;
    assertThat(findings(template)).noneMatch(TemplateFinding::isError);
    assertThat(findings(template.replace(replaced, replacement == null ? "" : replacement)))
        .anyMatch(finding -> finding.code().name().equals(code));
  }

  /** What the reader of the import delivers. */
  private static class Read implements CsvTransactionReader.Target {
    private final List<List<ImportProperties>> transactions = new ArrayList<>();
    private final List<Integer> failed = new ArrayList<>();
    private final List<Integer> ignored = new ArrayList<>();

    @Override
    public void transaction(List<ImportProperties> rows) {
      transactions.add(rows);
    }

    @Override
    public void failedLine(int lineNumber, CsvTransactionReader.ParsedLine line) {
      failed.add(lineNumber);
    }

    @Override
    public void ignoredLine(int lineNumber) {
      ignored.add(lineNumber);
    }
  }

  private static Read read(String templateText, String file) throws IOException {
    TemplateConfigurationAndStateCsv template = configuration(templateText);
    template.parseTemplate();
    BufferedReader reader = new BufferedReader(new StringReader(file));
    assertThat(template.isValidTemplateForForm(reader.readLine())).isTrue();
    var read = new Read();
    new CsvTransactionReader(template).read(reader, read);
    return read;
  }

  private static List<TemplateFinding> findings(String text) {
    return configuration(text).parseTemplate();
  }

  private static TemplateConfigurationAndStateCsv configuration(String text) {
    var template = new ImportTransactionTemplate();
    template.setTemplateAsTxt(text);
    template.copyPurposeInTextToFieldPurpose();
    return new TemplateConfigurationAndStateCsv(template, Locale.GERMAN, null);
  }

  private static List<String> blocks(String text) {
    Matcher matcher = Pattern.compile("(?ms)^```\\n(.*?)^```$").matcher(text);
    List<String> blocks = new ArrayList<>();
    while (matcher.find()) {
      blocks.add(matcher.group(1));
    }
    return blocks;
  }

  private static String guide() throws IOException {
    try (var stream = CsvTemplateGuideTest.class.getResourceAsStream("/importtemplate/guide-csv.md")) {
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
  }
}
