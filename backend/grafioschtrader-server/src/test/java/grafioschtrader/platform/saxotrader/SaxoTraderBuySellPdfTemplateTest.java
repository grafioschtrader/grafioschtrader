package grafioschtrader.platform.saxotrader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.pdf.ImportTransactionHelperPdf;
import grafioschtrader.platformimport.pdf.ParseFormInputPDFasTXT;
import grafioschtrader.platformimport.pdf.TemplateConfigurationPDFasTXT;
import grafioschtrader.types.TransactionType;

/**
 * Tests the Saxo Bank CH trade template (trade details report) through the real parser without a Spring context or
 * database writes. Saxo labels the trade time "Handelszeit" in older reports and "Ausführungszeit" in newer ones, and
 * prints either of two apostrophes as thousand separator; one template has to read all of them.
 */
class SaxoTraderBuySellPdfTemplateTest {

  private static final String ROOT = "/saxo_trader/";
  private static final Locale USER_LOCALE = Locale.forLanguageTag("de-CH");

  @ParameterizedTest
  @CsvSource({ "SaxoTrader_Kauf_CHF_CHF_01,ACCUMULATE,2025-05-09T16:27:41,IE00BMC38736,635,31.5,CHF,16,30,-20048.50",
      "SaxoTrader_Verkauf_CHF_CHF_01,REDUCE,2025-07-30T16:24:03,IE00BMC38736,635,40.08,CHF,20.36,38.18,25392.26",
      "SaxoTrader_Kauf_Aktie_USD_USD_01,ACCUMULATE,2026-12-10T17:45:05,US67066G1040,120,126.88,USD,12.18,22.84,"
          + "-15260.62" })
  void parsesBuyAndSell(String file, TransactionType type, LocalDateTime time, String isin, double units,
      double quotation, String cashCurrency, double fees, double taxes, double amount) throws Exception {
    ImportTransactionPos pos = parse(resource(file + ".txt"));
    assertThat(pos.getTransactionType()).isEqualTo(type);
    assertThat(pos.getTransactionTime()).isEqualTo(time);
    assertThat(pos.getIsin()).isEqualTo(isin);
    assertThat(pos.getUnits()).isEqualTo(units);
    assertThat(pos.getQuotation()).isCloseTo(quotation, within(0.000001));
    assertThat(pos.getCurrencyAccount()).isEqualTo(cashCurrency);
    assertThat(pos.getCurrencyExRate()).isNull();
    assertThat(pos.getTransactionCost()).isCloseTo(fees, within(0.000001));
    assertThat(pos.getTaxCost()).isCloseTo(taxes, within(0.000001));
    pos.calcDiffCashaccountAmountWhenPossible();
    assertThat(pos.getCashaccountAmount()).isCloseTo(amount, within(0.000001));
    assertThat(pos.getDiffCashaccountAmount()).isZero();
  }

  private ImportTransactionPos parse(String input) throws Exception {
    ImportTransactionTemplate template = template(resource("template/buy_sell_instrument-PDF-20180101-de.tmpl"));
    new TemplateConfigurationPDFasTXT(template, USER_LOCALE).parseTemplateAndThrowError(true);
    ParseFormInputPDFasTXT parser = new ParseFormInputPDFasTXT(input,
        ImportTransactionHelperPdf.readTemplates(List.of(template), USER_LOCALE));
    List<ImportProperties> result = parser.parseInput();
    assertThat(result)
        .as("Last matching property: %s", parser.getLastMatchingProperties().get(0).getLastMatchingProperty())
        .isNotNull().hasSize(1);
    return ImportTransactionPos.createFromImportPropertiesSecurity(result);
  }

  private ImportTransactionTemplate template(String text) {
    ImportTransactionTemplate template = new ImportTransactionTemplate();
    template.setTemplateAsTxt(text);
    template.setValidSince(LocalDate.of(2018, 1, 1));
    template.copyPurposeInTextToFieldPurpose();
    return template;
  }

  private String resource(String name) throws Exception {
    try (InputStream stream = getClass().getResourceAsStream(ROOT + name)) {
      assertThat(stream).as(name).isNotNull();
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
