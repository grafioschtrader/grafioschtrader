package grafioschtrader.platform;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.User;
import grafioschtrader.common.GuardedText;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platform.CsvTransactionReader.ParsedLine;
import grafioschtrader.platform.ImportTemplateCheckService.DocumentFindingCode;
import grafioschtrader.platform.ImportTemplateCheckService.Finding;
import grafioschtrader.platform.ImportTemplateCheckService.Findings;
import grafioschtrader.platform.ImportTemplateCheckService.Result;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.TemplateFindingCode;
import grafioschtrader.platformimport.TemplateFindingCode.Severity;
import grafioschtrader.platformimport.csv.TemplateConfigurationAndStateCsv;
import grafioschtrader.repository.SecurityJpaRepository;

/**
 * Tells what an import would make of a CSV file with one template, stored or not. The user chooses the template for a
 * CSV file, so unlike with PDF no templates compete. Lines are read and combined by the reader of the import and
 * nothing is changed.
 */
@Service
public class ImportCsvTemplateCheckService {

  private final ImportTemplateCheckService checkService;
  private final SecurityJpaRepository securities;

  public ImportCsvTemplateCheckService(ImportTemplateCheckService checkService, SecurityJpaRepository securities) {
    this.checkService = checkService;
    this.securities = securities;
  }

  /**
   * A column of the file.
   *
   * @param field the field it is assigned to, null when the template leaves it out
   */
  public record Column(String header, String field) {
  }

  /**
   * An import position.
   *
   * @param lines  the lines it was created from, counted from 1 with the header
   * @param result the values and the calculation, null for a line that cannot be read
   */
  public record Position(List<Integer> lines, Result result, List<Finding> findings) {
  }

  /**
   * The result of a check. With an error in the rules of the template or a missing column no line was read.
   *
   * @param missingColumns headers the template expects and the file does not have
   * @param ignoredLines   lines the template wants to be left out
   */
  public record CsvTemplateCheck(List<Finding> findings, List<Column> columns, List<String> missingColumns,
      List<Position> positions, List<Integer> ignoredLines) {
  }

  /**
   * Checks the text of a CSV file.
   *
   * @param template a draft, or a detached stored template with the purpose in its text
   * @param stored   whether the template is a stored one; it is used like in an import, despite errors that only refuse
   *                 saving
   * @param document the header and some lines of the file
   * @param user     the user whose locale and tenant count
   */
  @Transactional(readOnly = true)
  public CsvTemplateCheck check(ImportTransactionTemplate template, boolean stored, String document, User user) {
    Locale locale = user.createAndGetJavaLocale();
    List<Finding> rules = new ArrayList<>(checkService.checkRules(template, locale));
    if (rules.stream().anyMatch(finding -> stored ? preventsImport(finding) : finding.severity() == Severity.ERROR)) {
      return new CsvTemplateCheck(rules, List.of(), List.of(), List.of(), List.of());
    }
    var configuration = new TemplateConfigurationAndStateCsv(template, locale, null);
    configuration.parseTemplate();
    try (BufferedReader reader = new BufferedReader(new StringReader(document))) {
      String[] headers = CsvTransactionReader.split(reader.readLine().replace("\uFEFF", ""),
          configuration.getDelimiterField());
      boolean valid = configuration.isValidTemplateForForm(headers);
      Map<Integer, String> fields = configuration.getColumnPropertyMapping();
      List<Column> columns = new ArrayList<>();
      for (int i = 0; i < headers.length; i++) {
        columns.add(new Column(headers[i].strip(), fields.get(i)));
      }
      List<String> missing = missingColumns(configuration, headers);
      Collector collector = new Collector(user, locale);
      if (valid) {
        readLines(configuration, reader, collector, rules, template);
      } else {
        rules.addAll(headerFindings(columns, missing, locale));
      }
      return new CsvTemplateCheck(rules, columns, missing, collector.sortedPositions(), collector.ignoredLines);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static boolean preventsImport(Finding finding) {
    TemplateFindingCode code = TemplateFindingCode.valueOf(finding.code());
    return code.isBlocking() || code == TemplateFindingCode.OWN_CSV_IMPORT
        || code == TemplateFindingCode.DELIMITER_MISSING;
  }

  private void readLines(TemplateConfigurationAndStateCsv configuration, BufferedReader reader, Collector collector,
      List<Finding> rules, ImportTransactionTemplate template) throws IOException {
    try {
      new CsvTransactionReader(configuration).read(reader, collector);
    } catch (GuardedText.TooSlowException e) {
      Findings findings = checkService.createFindings(collector.locale);
      findings.add(DocumentFindingCode.REGEX_SLOW, template.getTemplatePurpose());
      rules.addAll(findings.list());
    }
  }

  private static List<String> missingColumns(TemplateConfigurationAndStateCsv configuration, String[] headers) {
    Set<String> missing = new TreeSet<>(configuration.getColumnHeaders());
    Arrays.stream(headers).map(String::strip).forEach(missing::remove);
    return List.copyOf(missing);
  }

  /** Why the file does not fit: a column is missing, or a header occurs twice so that nobody knows which one counts. */
  private List<Finding> headerFindings(List<Column> columns, List<String> missing, Locale locale) {
    Findings findings = checkService.createFindings(locale);
    missing.forEach(header -> findings.add(DocumentFindingCode.COLUMN_MISSING, header));
    columns.stream().filter(column -> column.field() != null)
        .collect(Collectors.groupingBy(Column::header, Collectors.counting())).forEach((header, count) -> {
          if (count > 1) {
            findings.add(DocumentFindingCode.COLUMN_AMBIGUOUS, header);
          }
        });
    return findings.list();
  }

  /** Turns what the reader delivers into the answer. */
  private final class Collector implements CsvTransactionReader.Target {
    private final List<Position> positions = new ArrayList<>();
    private final List<Integer> ignoredLines = new ArrayList<>();
    private final User user;
    private final Locale locale;

    private Collector(User user, Locale locale) {
      this.user = user;
      this.locale = locale;
    }

    @Override
    public void transaction(List<ImportProperties> rows) {
      // Creating a position converts the values, therefore the ones of the file are taken before
      Map<Integer, Map<String, Object>> valuesByLine = rows.stream()
          .collect(Collectors.toMap(ImportProperties::getFileOrLineNumber, ImportProperties::getFieldValues));
      List<ImportTransactionPos> created = TransactionImportHelper.createPositions(user.getIdTenant(), null, null, null,
          rows, securities);
      for (ImportTransactionPos position : created) {
        // A transfer becomes two positions, one for each line
        List<Integer> lines = created.size() == 1 ? rows.stream().map(ImportProperties::getFileOrLineNumber).toList()
            : List.of(position.getIdFilePart());
        Findings findings = checkService.createFindings(locale);
        Result result = checkService.createResult(lines.stream().map(valuesByLine::get).toList(), position, findings);
        positions.add(new Position(lines, result, findings.list()));
      }
    }

    @Override
    public void failedLine(int lineNumber, ParsedLine line) {
      Findings findings = checkService.createFindings(locale);
      if (line.failedValue() != null) {
        findings.add(DocumentFindingCode.VALUE_NOT_READABLE, line.failedProperty(), line.failedValue());
      } else if (line.failedProperty() != null) {
        findings.add(DocumentFindingCode.EMPTY_REQUIRED_VALUE, line.failedProperty());
      } else {
        findings.add(DocumentFindingCode.LINE_INCOMPLETE);
      }
      positions.add(new Position(List.of(lineNumber), null, findings.list()));
    }

    @Override
    public void ignoredLine(int lineNumber) {
      ignoredLines.add(lineNumber);
    }

    private List<Position> sortedPositions() {
      return positions.stream().sorted(Comparator.comparing(position -> Collections.min(position.lines()))).toList();
    }
  }
}
