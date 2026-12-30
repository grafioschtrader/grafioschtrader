package grafioschtrader.platform.degiro;

import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import grafioschtrader.entities.ImportTransactionHead;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platform.GenericTransactionImport;
import grafioschtrader.platform.GenericTransactionImportCSV;
import grafioschtrader.platformimport.csv.TemplateConfigurationAndStateCsv;

@Component
public class DegiroTransactionImport extends GenericTransactionImport {

  public DegiroTransactionImport() {
    super("degiro", "DEGIRO");
  }

  @Override
  public GenericTransactionImportCSV getCSVImporter(ImportTransactionHead importTransactionHead,
      MultipartFile uploadFile, List<ImportTransactionTemplate> importTransactionTemplateList) {
    return new DegiroTransactionImportCSV(importTransactionHead, uploadFile, importTransactionTemplateList);
  }

  /**
   * Selects the reader for the account statement when the chosen template assigns booking texts. The templateId is no
   * criterion, because every language needs its own.
   */
  @Override
  protected GenericTransactionImportCSV getCSVImporter(ImportTransactionHead importTransactionHead,
      MultipartFile uploadFile, List<ImportTransactionTemplate> importTransactionTemplateList,
      Integer idTransactionImportTemplate) {
    boolean accountStatement = importTransactionTemplateList.stream()
        .filter(template -> template.getIdTransactionImportTemplate().equals(idTransactionImportTemplate))
        .anyMatch(template -> TemplateConfigurationAndStateCsv.containsBookingText(template.getTemplateAsTxt()));
    return accountStatement
        ? new DegiroAccountImportCSV(importTransactionHead, uploadFile, importTransactionTemplateList)
        : super.getCSVImporter(importTransactionHead, uploadFile, importTransactionTemplateList,
            idTransactionImportTemplate);
  }

  /** The transactions have no column for buying and selling, the bookings of the statement have to be combined. */
  @Override
  public boolean hasOwnCsvReader() {
    return true;
  }

}
