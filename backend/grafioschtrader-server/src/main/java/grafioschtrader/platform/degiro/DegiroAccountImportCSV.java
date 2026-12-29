package grafioschtrader.platform.degiro;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;

import org.springframework.web.multipart.MultipartFile;

import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafioschtrader.entities.ImportTransactionHead;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platform.CsvImportRun;
import grafioschtrader.platform.GenericTransactionImportCSV;
import grafioschtrader.platform.ImportPosDraft;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.csv.CsvBookingKind;
import grafioschtrader.platformimport.csv.CsvRecords;
import grafioschtrader.platformimport.csv.CsvRecords.CsvRecord;
import grafioschtrader.types.ImportKnownOtherFlags;

/**
 * Imports the account statement of DEGIRO ({@code Account.csv}) as DEGIRO delivers it. The statement contains every
 * booking, but spreads a transaction over several lines, whose meaning is given only by their text. The file is
 * therefore evaluated as a whole and saved completely or not at all.
 */
public class DegiroAccountImportCSV extends GenericTransactionImportCSV {

  /** Name DEGIRO prints for the time column, cut off. */
  private static final String HEADER_TIME_CUT = "Uhrze";
  private static final String HEADER_TIME = "Uhrzeit";

  /** Appended to the name of a column to name the unnamed column to its right. */
  private static final String UNNAMED_SUFFIX = " 2";

  private int columnCount;

  public DegiroAccountImportCSV(ImportTransactionHead importTransactionHead, MultipartFile uploadFile,
      List<ImportTransactionTemplate> importTransactionTemplateList) {
    super(importTransactionHead, uploadFile, importTransactionTemplateList);
  }

  @Override
  protected String[] splitLine(String line, String delimiter) {
    List<CsvRecord> records = CsvRecords.parse(line, delimiter.charAt(0), false);
    return records.isEmpty() ? new String[0] : records.getFirst().fields().toArray(String[]::new);
  }

  /**
   * Names the columns of an amount, which have no name of their own: the named column to their left contains the
   * currency. A repeated name is rejected, because it could hide a missing column.
   */
  @Override
  protected String[] adaptHeader(String[] header) {
    String[] adapted = new String[header.length];
    for (int i = 0; i < header.length; i++) {
      String name = header[i].strip();
      if (name.isEmpty() && i > 0) {
        name = adapted[i - 1] + UNNAMED_SUFFIX;
      }
      adapted[i] = name.equals(HEADER_TIME_CUT) ? HEADER_TIME : name;
    }
    if (Arrays.stream(adapted).distinct().count() != adapted.length) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.import.column.missmatch", null);
    }
    columnCount = adapted.length;
    return adapted;
  }

  @Override
  protected void importDataLines(CsvImportRun run, BufferedReader reader) throws IOException {
    StringWriter text = new StringWriter();
    reader.transferTo(text);
    // The header was read before, so the first record begins in the second line
    List<CsvRecord> records = CsvRecords.parse(text.toString(), run.template().getDelimiterField().charAt(0), false)
        .stream().map(r -> new CsvRecord(r.line() + 1, r.fields())).toList();
    DegiroStatement statement = DegiroStatement.read(records, columnCount, run.template());
    List<ImportPosDraft> drafts = new ArrayList<>();
    for (DegiroBooking booking : DegiroAccountEvaluator.evaluate(statement, run.template())) {
      if (booking.isFailed()) {
        drafts.add(toFailedDraft(run, booking));
      } else if (booking.kind() == CsvBookingKind.FX) {
        List<ImportPosDraft> sides = booking.properties().stream().map(ip -> toDraft(run, booking, List.of(ip)))
            .toList();
        ImportPosDraft.connect(sides.getFirst(), sides.getLast());
        drafts.addAll(sides);
      } else if (!booking.properties().isEmpty()) {
        drafts.add(toDraft(run, booking, booking.properties()));
      }
    }
    run.importTransactionPosJpaRepository().saveNewPositions(drafts);
  }

  private ImportPosDraft toDraft(CsvImportRun run, DegiroBooking booking, List<ImportProperties> properties) {
    ImportTransactionPos position = switch (booking.kind()) {
    case BUY, SELL, DIVIDEND, CAPITAL_REPAYMENT -> createSecurityTransaction(run.importTransactionTemplate(),
        run.cashaccountList(), properties, run.fileName(), run.securityJpaRepository());
    default -> ImportTransactionPos.createFromImportPropertiesSuccess(importTransactionHead.getIdTenant(),
        run.fileName(), importTransactionHead.getIdTransactionHead(),
        run.importTransactionTemplate().getIdTransactionImportTemplate(), properties.getFirst());
    };
    position.setTransactionTypeImp(booking.kind().name());
    setCashaccountAndCheckReadyState(run.cashaccountList(), position, run.importTransactionPosJpaRepository());
    return ImportPosDraft.of(position);
  }

  /** The position gets no transaction type, but everything the user needs to record the booking. */
  private ImportPosDraft toFailedDraft(CsvImportRun run, DegiroBooking booking) {
    DegiroAccountRow lead = booking.lead();
    ImportTransactionPos position = new ImportTransactionPos(importTransactionHead.getIdTenant(), run.fileName(),
        importTransactionHead.getIdTransactionHead());
    position.setIdFilePart(lead.line());
    position.setTransactionTime(lead.time());
    position.setTransactionTypeImp(booking.kind() == null ? null : booking.kind().name());
    position.setSecurityNameImp(DegiroAccountEvaluator.shortProduct(lead));
    position.setIsin(DegiroAccountEvaluator.isValidIsin(lead.isin()) ? lead.isin() : null);
    position.setKnownOtherFlags(EnumSet.noneOf(ImportKnownOtherFlags.class));
    var openAmount = booking.openAmount();
    if (openAmount != null) {
      position.setCurrencyAccount(openAmount.getKey());
      position.setCashaccountAmount(DegiroAccountEvaluator.toAmount(openAmount.getValue()));
    }
    return ImportPosDraft.failed(position, run.importTransactionTemplate().getIdTransactionImportTemplate(),
        DegiroStatement.TEXT, booking.messageKey(), booking.messageArg());
  }
}
