package grafioschtrader.platform;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import org.mozilla.universalchardet.UniversalDetector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.multipart.MultipartFile;

import grafiosch.common.ValueFormatConverter;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafioschtrader.common.GuardedText;
import grafioschtrader.entities.ImportTransactionHead;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionPosFailed;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platform.CsvTransactionReader.ParsedLine;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.csv.ImportTransactionHelperCsv;
import grafioschtrader.platformimport.csv.TemplateConfigurationAndStateCsv;
import grafioschtrader.repository.ImportTransactionPosFailedJpaRepository;
import grafioschtrader.repository.ImportTransactionPosJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;

/**
 * Generic CSV transaction importer supporting template-based parsing with advanced transaction grouping and encoding
 * detection.
 *
 * <p>
 * This class provides comprehensive CSV import functionality that can handle transaction files from various trading
 * platforms. It features automatic encoding detection, template-based field mapping, multi-line transaction support,
 * day-based transaction grouping, and sophisticated error handling. The importer can process CSV files where single
 * financial transactions span multiple rows or where transactions need to be grouped by order numbers.
 * </p>
 *
 * <h3>Key Features</h3>
 *
 * <h4>Automatic Encoding Detection</h4>
 * <p>
 * Identifies the file encoding without user input: content that is well-formed UTF-8 is read as UTF-8, everything else
 * is handed to Mozilla's UniversalDetector. This ensures proper handling of international characters both in the UTF-8
 * export of Grafioschtrader itself and in the legacy single byte exports of various trading platforms.
 * </p>
 *
 * <h4>Template-Based Parsing</h4>
 * <p>
 * Employs configurable templates that define:
 * </p>
 * <ul>
 * <li>Column-to-field mappings for extracting transaction properties</li>
 * <li>Data type conversion rules for dates, numbers, and text fields</li>
 * <li>Transaction type recognition patterns</li>
 * <li>Line filtering rules to ignore header/footer rows</li>
 * </ul>
 *
 * <h4>Multi-Line Transaction Support</h4>
 * <p>
 * Handles complex transactions that span multiple CSV rows using order-based grouping:
 * </p>
 * <ul>
 * <li><b>Order-based grouping:</b> Transactions with the same order number are processed together</li>
 * <li><b>Single transactions:</b> Rows without order numbers or with "0" orders are processed individually</li>
 * <li><b>Day boundaries:</b> Transaction groups are automatically split at day boundaries</li>
 * </ul>
 *
 * <h4>Day-Based Processing</h4>
 * <p>
 * Automatically groups transactions by trading day, ensuring that multi-row transactions spanning different days are
 * properly separated and processed in distinct batches.
 * </p>
 *
 * <h3>CSV Processing Workflow</h3>
 * <ol>
 * <li><b>Encoding Detection:</b> Automatically detects file character encoding</li>
 * <li><b>Template Selection:</b> Validates CSV header against specified template</li>
 * <li><b>Line-by-Line Processing:</b> Parses data rows with field validation</li>
 * <li><b>Transaction Grouping:</b> Groups rows by day and order number</li>
 * <li><b>Import Position Creation:</b> Converts grouped data to import positions</li>
 * <li><b>Error Recording:</b> Captures parsing failures with diagnostic information</li>
 * </ol>
 *
 * <h3>Template Validation</h3>
 * <p>
 * The importer validates that the CSV header matches the expected template structure:
 * </p>
 * <ul>
 * <li>Required columns must be present in the header</li>
 * <li>Column order can vary but must match template mapping</li>
 * <li>Template ID must exist in the provided template list</li>
 * <li>Field delimiters and data formats must match template configuration</li>
 * </ul>
 *
 * <h3>Error Handling</h3>
 * <p>
 * Comprehensive error handling includes:
 * </p>
 * <ul>
 * <li><b>Template Mismatch:</b> Clear error messages for header/template conflicts</li>
 * <li><b>Data Conversion Errors:</b> Field-specific error reporting with line numbers</li>
 * <li><b>Line Filtering:</b> Configurable rules to ignore invalid or header rows</li>
 * <li><b>Partial Success:</b> Continues processing valid rows even when some rows fail</li>
 * </ul>
 *
 * <h3>Line Filtering</h3>
 * <p>
 * Supports flexible line filtering to ignore unwanted rows based on field values:
 * </p>
 * <ul>
 * <li>Regex patterns for field value matching</li>
 * <li>Multi-field filtering rules</li>
 * <li>Header and footer row exclusion</li>
 * </ul>
 *
 * <h3>Bond Transaction Support</h3>
 * <p>
 * Special handling for bond transactions with percentage-based pricing and bond indicators that require different
 * processing logic than standard equity transactions.
 * </p>
 */
public class GenericTransactionImportCSV extends GenericTransactionImportCsvPdfBase {

  /** Size of the column for the reason of a line that could not be read. */
  private static final int MAX_LENGTH_ERROR = 120;

  /** CSV file to be imported. */
  private final MultipartFile uploadFile;

  /** Detected character encoding for the CSV file. */
  private String encoding;
  private final Logger log = LoggerFactory.getLogger(this.getClass());

  /**
   * Creates a new CSV transaction importer with automatic encoding detection. Immediately analyzes the file to
   * determine the appropriate character encoding for proper text processing during import.
   *
   * @param importTransactionHead         Import session container with portfolio and account information
   * @param uploadFile                    CSV file containing transaction data to import
   * @param importTransactionTemplateList Available CSV templates for parsing
   */
  public GenericTransactionImportCSV(final ImportTransactionHead importTransactionHead, MultipartFile uploadFile,
      List<ImportTransactionTemplate> importTransactionTemplateList) {
    super(importTransactionHead, importTransactionTemplateList);
    this.uploadFile = uploadFile;
    detectEncodingOfFile();
  }

  /**
   * Imports transaction data from the CSV file using the specified template. Processes the entire file with
   * template-based parsing, transaction grouping, and comprehensive error handling for invalid or incomplete data.
   *
   * @param importTransactionPosJpaRepository       Repository for persisting successful import positions
   * @param securityJpaRepository                   Repository for resolving security instruments
   * @param importTransactionPosFailedJpaRepository Repository for recording failed import attempts
   * @param userLocale                              User's locale for number and date formatting
   * @param templateId                              Specific template ID to use for parsing the CSV structure
   * @throws IOException if file reading or processing fails
   */
  public void importCSV(ImportTransactionPosJpaRepository importTransactionPosJpaRepository,
      SecurityJpaRepository securityJpaRepository,
      ImportTransactionPosFailedJpaRepository importTransactionPosFailedJpaRepository, Locale userLocale,
      Integer templateId) throws IOException {
    // Only the chosen template is read, so that a faulty one of the same group does not stop the import
    Map<TemplateConfigurationAndStateCsv, ImportTransactionTemplate> templateScannedMap = ImportTransactionHelperCsv
        .readTemplates(importTransactionTemplateList.stream()
            .filter(template -> template.getIdTransactionImportTemplate().equals(templateId)).toList(), userLocale);
    parseCsv(templateScannedMap, importTransactionPosJpaRepository, securityJpaRepository,
        importTransactionPosFailedJpaRepository, templateId);
  }

  /**
   * Checks the header against the chosen template and hands the data lines over to
   * {@link #importDataLines(CsvImportRun, BufferedReader)}.
   *
   * @param templateScannedMap                      Available templates mapped to their configurations
   * @param importTransactionPosJpaRepository       Repository for persisting import positions
   * @param securityJpaRepository                   Repository for resolving security instruments
   * @param importTransactionPosFailedJpaRepository Repository for recording failures
   * @param idTransactionImportTemplate             Required template ID for CSV processing
   * @throws IOException if file reading fails
   */
  private void parseCsv(Map<TemplateConfigurationAndStateCsv, ImportTransactionTemplate> templateScannedMap,
      ImportTransactionPosJpaRepository importTransactionPosJpaRepository, SecurityJpaRepository securityJpaRepository,
      ImportTransactionPosFailedJpaRepository importTransactionPosFailedJpaRepository,
      Integer idTransactionImportTemplate) throws IOException {
    if (uploadFile.isEmpty()) {
      return;
    }
    TemplateConfigurationAndStateCsv template = getTemplate(templateScannedMap, idTransactionImportTemplate);
    try (InputStream is = uploadFile.getInputStream();
        BufferedReader reader = new BufferedReader(new InputStreamReader(is, encoding))) {
      String headerLine = reader.readLine().replaceAll("\\uFEFF", "");
      if (!template.isValidTemplateForForm(adaptHeader(splitLine(headerLine, template.getDelimiterField())))) {
        // Template does not have required columns
        throw new GeneralNotTranslatedWithArgumentsException("gt.import.column.missmatch", null);
      }
      importDataLines(
          new CsvImportRun(template, templateScannedMap.get(template), CsvTransactionReader.createConverter(template),
              uploadFile.getOriginalFilename(),
              importTransactionHead.getSecurityaccount().getPortfolio().getCashaccountList(),
              importTransactionPosJpaRepository, securityJpaRepository, importTransactionPosFailedJpaRepository),
          reader);
    } catch (GuardedText.TooSlowException e) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.imptemplate.check.regex.slow",
          new Object[] { templateScannedMap.get(template).getTemplatePurpose() });
    }
  }

  /**
   * Splits one line of the file into its fields.
   *
   * @param line      the line without line break
   * @param delimiter field separator of the template
   * @return the fields, empty ones included
   */
  protected String[] splitLine(String line, String delimiter) {
    return CsvTransactionReader.split(line, delimiter);
  }

  /**
   * Gives a platform the opportunity to name columns that have no usable name in its file, so that a template can refer
   * to them.
   *
   * @param header column headers of the file
   * @return the column headers a template is compared with, in the same order
   */
  protected String[] adaptHeader(String[] header) {
    return header;
  }

  /**
   * Evaluates the lines after the header and saves an import position for every transaction and every line that could
   * not be read.
   *
   * @param run    the chosen template and the target of the import
   * @param reader reader positioned at the first line after the header
   * @throws IOException if file reading fails
   */
  protected void importDataLines(CsvImportRun run, BufferedReader reader) throws IOException {
    TemplateConfigurationAndStateCsv template = run.template();
    var csvReader = new CsvTransactionReader(template, line -> splitLine(line, template.getDelimiterField()),
        (lineNumber, values) -> parseDataLine(lineNumber, values, template, run.valueFormatConverter()));
    csvReader.read(reader, new CsvTransactionReader.Target() {
      @Override
      public void transaction(List<ImportProperties> rows) {
        checkAndSaveSuccessImportTransaction(run.importTransactionTemplate(), run.cashaccountList(), rows,
            run.fileName(), run.importTransactionPosJpaRepository(), run.securityJpaRepository());
      }

      @Override
      public void failedLine(int lineNumber, ParsedLine line) {
        saveFailedLine(run, line, lineNumber);
      }
    });
  }

  /**
   * Determines the character encoding of the uploaded CSV file, falling back to UTF-8 when the file cannot be read.
   */
  private void detectEncodingOfFile() {
    try {
      encoding = resolveCharset(uploadFile.getBytes());
      log.info("Encoding for file {} was resolved as {}", uploadFile.getOriginalFilename(), encoding);
    } catch (IOException e) {
      log.error("Encoding of file {} could not be detected", uploadFile.getOriginalFilename());
      encoding = StandardCharsets.UTF_8.name();
    }
  }

  /**
   * Resolves the character encoding of an uploaded text file. Content that decodes strictly as UTF-8 is treated as
   * UTF-8; the statistical detection of Mozilla's UniversalDetector is only consulted for byte sequences that UTF-8
   * cannot explain, and UTF-8 remains the fallback when even that yields nothing.
   *
   * <p>
   * The order matters. For a mostly ASCII UTF-8 file carrying only a handful of two byte sequences - which is exactly
   * what the Grafioschtrader CSV export produces - the detector reports GB18030. Reading the file that way turns the
   * umlauts of the German template header (Titelw&auml;hrung, W&auml;hrung) into CJK characters, so
   * {@code isValidTemplateForForm} no longer maps all columns and the import fails with
   * {@code gt.import.column.missmatch}. Legacy single byte files keep working: a cp1252 or latin-1 file containing an
   * umlaut is not valid UTF-8 and therefore still goes through the detector.
   * </p>
   *
   * @param content the complete content of the uploaded file
   * @return the name of the character encoding to read the file with, never null
   */
  public static String resolveCharset(byte[] content) {
    if (isValidUtf8(content)) {
      return StandardCharsets.UTF_8.name();
    }
    try {
      String detected = UniversalDetector.detectCharset(new ByteArrayInputStream(content));
      return detected == null ? StandardCharsets.UTF_8.name() : detected;
    } catch (IOException e) {
      // Cannot happen on an in-memory stream, but the detector declares it for its file based overloads.
      return StandardCharsets.UTF_8.name();
    }
  }

  /**
   * Checks whether the given bytes form a well-formed UTF-8 sequence. Pure ASCII qualifies, which is harmless because
   * ASCII is byte identical in every encoding the import supports.
   *
   * @param content the bytes to test
   * @return true when the content decodes as UTF-8 without a malformed or unmappable byte
   */
  private static boolean isValidUtf8(byte[] content) {
    CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT);
    try {
      decoder.decode(ByteBuffer.wrap(content));
      return true;
    } catch (CharacterCodingException e) {
      return false;
    }
  }

  /**
   * Reads the fields of a line. A platform with rules of its own completes or corrects the values here.
   *
   * @param lineNumber           number of the line in the file
   * @param values               the fields of the line
   * @param template             the chosen template
   * @param valueFormatConverter converts the values
   */
  protected ParsedLine parseDataLine(Integer lineNumber, String[] values, TemplateConfigurationAndStateCsv template,
      ValueFormatConverter valueFormatConverter) {
    return CsvTransactionReader.parseLine(lineNumber, values, template, valueFormatConverter);
  }

  /**
   * Saves an import position for a line that could not be read, with the last field that was read and the reason.
   *
   * @param run        the chosen template and the target of the import
   * @param line       what is known about the line
   * @param lineNumber number of the line in the file
   */
  private void saveFailedLine(CsvImportRun run, ParsedLine line, Integer lineNumber) {
    ImportTransactionPos importTransactionPos = new ImportTransactionPos(importTransactionHead.getIdTenant(),
        run.fileName(), importTransactionHead.getIdTransactionHead());
    importTransactionPos.setIdFilePart(lineNumber);
    importTransactionPos = run.importTransactionPosJpaRepository().saveNewPosWithLimitCheck(importTransactionPos);
    run.importTransactionPosFailedJpaRepository()
        .save(new ImportTransactionPosFailed(importTransactionPos.getIdTransactionPos(),
            run.importTransactionTemplate().getIdTransactionImportTemplate(), line.lastSuccessProperty(),
            line.errorMessage() == null ? "Incomplete information"
                : StringUtils.left(line.errorMessage(), MAX_LENGTH_ERROR)));
  }

  /**
   * Finds the template chosen by the user.
   *
   * @param templateScannedMap          Available templates mapped to their configurations
   * @param idTransactionImportTemplate ID of the chosen template, null when none was sent
   * @return configuration of the template
   * @throws GeneralNotTranslatedWithArgumentsException if there is no such template
   */
  private TemplateConfigurationAndStateCsv getTemplate(
      Map<TemplateConfigurationAndStateCsv, ImportTransactionTemplate> templateScannedMap,
      Integer idTransactionImportTemplate) {
    return templateScannedMap.entrySet().stream()
        .filter(e -> e.getValue().getIdTransactionImportTemplate().equals(idTransactionImportTemplate)).findFirst()
        .map(Map.Entry::getKey).orElseThrow(() -> new GeneralNotTranslatedWithArgumentsException("gt.import.csv.id",
            new Object[] { idTransactionImportTemplate }));
  }

}
