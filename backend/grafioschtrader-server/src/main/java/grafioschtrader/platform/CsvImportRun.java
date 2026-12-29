package grafioschtrader.platform;

import java.util.List;

import grafiosch.common.ValueFormatConverter;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platformimport.csv.TemplateConfigurationAndStateCsv;
import grafioschtrader.repository.ImportTransactionPosFailedJpaRepository;
import grafioschtrader.repository.ImportTransactionPosJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;

/**
 * Everything the evaluation of the data lines of one CSV file needs, once its header matches the chosen template.
 *
 * @param template                                configuration of the chosen template with its columns assigned
 * @param importTransactionTemplate               the chosen template
 * @param valueFormatConverter                    converter for the date and number formats of the template
 * @param fileName                                original name of the uploaded file
 * @param cashaccountList                         cash accounts of the portfolio
 * @param importTransactionPosJpaRepository       repository for the import positions
 * @param securityJpaRepository                   repository for resolving securities
 * @param importTransactionPosFailedJpaRepository repository for the reasons of failed positions
 */
public record CsvImportRun(TemplateConfigurationAndStateCsv template,
    ImportTransactionTemplate importTransactionTemplate, ValueFormatConverter valueFormatConverter, String fileName,
    List<Cashaccount> cashaccountList, ImportTransactionPosJpaRepository importTransactionPosJpaRepository,
    SecurityJpaRepository securityJpaRepository,
    ImportTransactionPosFailedJpaRepository importTransactionPosFailedJpaRepository) {
}
