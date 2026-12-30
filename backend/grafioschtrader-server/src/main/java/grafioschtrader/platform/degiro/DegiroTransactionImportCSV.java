package grafioschtrader.platform.degiro;

import java.util.List;

import org.springframework.web.multipart.MultipartFile;

import grafiosch.common.ValueFormatConverter;
import grafioschtrader.entities.ImportTransactionHead;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platform.CsvTransactionReader;
import grafioschtrader.platform.CsvTransactionReader.ParsedLine;
import grafioschtrader.platform.GenericTransactionImportCSV;
import grafioschtrader.platformimport.csv.TemplateConfigurationAndStateCsv;

public class DegiroTransactionImportCSV extends GenericTransactionImportCSV {

  /**
   * Degiro add 0.1 percentage for fx trades which are not included in the given currency exchange rate
   */
  public static double autoFXTranderCostFactorOnExchangeRate = 1.001;

  public DegiroTransactionImportCSV(ImportTransactionHead importTransactionHead, MultipartFile uploadFile,
      List<ImportTransactionTemplate> importTransactionTemplateList) {
    super(importTransactionHead, uploadFile, importTransactionTemplateList);
  }

  @Override
  protected ParsedLine parseDataLine(Integer lineNumber, String values[], TemplateConfigurationAndStateCsv template,
      ValueFormatConverter valueFormatConverter) {
    ParsedLine pl = super.parseDataLine(lineNumber, values, template, valueFormatConverter);
    if (template.getTemplateId() == 1 && pl.properties() != null && pl.properties().getUnits() != null) {
      pl.properties().setTransType(pl.properties().getUnits() < 0 ? "Sell" : "Buy");
      if (pl.properties().getOrder() == null) {
        pl.properties().setOrder(CsvTransactionReader.ORDER_NOTHING);
      }
      if (pl.properties().getCex() != null) {
        pl.properties().setCex(pl.properties().getCex() * autoFXTranderCostFactorOnExchangeRate);
      }
    }
    return pl;
  }
}
