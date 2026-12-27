package grafioschtrader.platform.saxotrader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.entities.Security;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.pdf.ImportTransactionHelperPdf;
import grafioschtrader.platformimport.pdf.ParseFormInputPDFasTXT;
import grafioschtrader.platformimport.pdf.TemplateConfigurationPDFasTXT;
import grafioschtrader.repository.ImportTransactionPosJpaRepository;
import grafioschtrader.repository.ImportTransactionPosJpaRepositoryImpl;
import grafioschtrader.types.TransactionType;

/**
 * Tests the Saxo Bank CH dividend template (Corporate Action Detail Report) through the real parser without a Spring
 * context or database writes. Reports with a quantity can use quotationDecimals to recover a rounded dividend. The US
 * report omits the quantity and lists two separate withholding taxes.
 */
class SaxoTraderDividendPdfTemplateTest {

  private static final String ROOT = "/saxo_trader/";
  private static final String USD_CHF = "SaxoTrader_Dividende_Quellensteuer_USD_CHF_01";
  private static final String US_DIVIDEND = "SaxoTrader_Dividende_Aktie_USD_02.txt";

  @Test
  void readsEachTaxOnceWhenTheTwoWithholdingsDiffer() throws Exception {
    String input = resource(US_DIVIDEND).replace("50.00 1.000000 50.00", "1'000.00 1.000000 1'000.00")
        .replaceFirst("-7[.]50 1[.]000000 -7[.]50", "-100.00 1.000000 -100.00")
        .replace("-7.50 1.000000 -7.50", "-150.00 1.000000 -150.00")
        .replace("35.00 1.000000 35.00", "750.00 1.000000 750.00");
    ImportTransactionPos pos = parse(input);
    assertThat(pos.getTaxCost()).isEqualTo(250.0);
    assertThat(pos.getCashaccountAmount()).isEqualTo(750.0);
    assertThat(pos.getTransactionTime()).isEqualTo(LocalDate.of(2026, 12, 23).atStartOfDay());
  }

  @ParameterizedTest
  @CsvSource({ "200,true", "199,false", ",false" })
  void reconcilesBothUsTaxesAgainstTheHoldingBeforeTheExDate(Double holding, boolean ready) throws Exception {
    ImportTransactionPos pos = parse(resource(US_DIVIDEND));
    assertThat(pos.getTransactionType()).isEqualTo(TransactionType.DIVIDEND);
    assertThat(pos.getTransactionTime()).isEqualTo(LocalDate.of(2026, 12, 23).atStartOfDay());
    assertThat(pos.getExDate()).isEqualTo(LocalDate.of(2026, 12, 2));
    assertThat(pos.getIsin()).isEqualTo("US67066G1040");
    assertThat(pos.getCurrencySecurity()).isEqualTo("USD");
    assertThat(pos.getCurrencyAccount()).isEqualTo("USD");
    assertThat(pos.getCurrencyExRate()).isNull();
    assertThat(pos.getUnits()).isNull();
    assertThat(pos.getQuotation()).isEqualTo(0.25);
    assertThat(pos.getTaxCost()).isEqualTo(15.0);
    assertThat(pos.getCashaccountAmount()).isEqualTo(35.0);

    pos.setIdTenant(7);
    pos.setIdTransactionHead(8);
    Security security = new Security();
    security.setIdSecuritycurrency(9);
    security.setCurrency("USD");
    pos.setSecurity(security);
    Cashaccount cash = new Cashaccount();
    cash.setCurrency("USD");
    pos.setCashaccount(cash);
    ImportTransactionPosJpaRepository positions = mock(ImportTransactionPosJpaRepository.class);
    when(positions.findDividendUnits(7, 8, 9, LocalDate.of(2026, 12, 1))).thenReturn(Optional.ofNullable(holding));
    ImportTransactionPosJpaRepositoryImpl repository = new ImportTransactionPosJpaRepositoryImpl();
    ReflectionTestUtils.setField(repository, "importTransactionPosJpaRepository", positions);
    repository.setCheckReadyForSingleTransaction(pos);
    assertThat(pos.getUnits()).isEqualTo(holding);
    assertThat(pos.isReadyForTransaction()).isEqualTo(ready);
    if (ready) {
      assertThat(pos.getDiffCashaccountAmount()).isZero();
    }
  }

  @ParameterizedTest
  @CsvSource({ USD_CHF + ",2026-09-30,2026-09-17,IE00B3RBWM25,340,0.54,0.54336968,USD,CHF,0.833672,46.19,115.51",
      "SaxoTrader_Dividende_Quellensteuer_EUR_EUR_01,2026-09-30,2026-09-17,IE000LX17BP9,3500,0.04,0.0388,EUR,EUR,,"
          + "33.95,101.85",
      "SaxoTrader_Zins_Dividende_USD_CHF_01,2026-01-28,2026-01-15,IE00B5M4WH52,400,1.36,1.36319348,USD,CHF,0.765647,0,"
          + "417.49" })
  void parsesDividendAndReplacesRoundedQuotation(String file, LocalDate payDate, LocalDate exDate, String isin,
      double units, double printedQuotation, double exactQuotation, String securityCurrency, String cashCurrency,
      Double rate, double taxes, double amount) throws Exception {
    ImportTransactionPos pos = parse(resource(file + ".txt"));
    assertThat(pos.getTransactionType()).isEqualTo(TransactionType.DIVIDEND);
    assertThat(pos.getTransactionTime()).isEqualTo(payDate.atStartOfDay());
    assertThat(pos.getExDate()).isEqualTo(exDate);
    assertThat(pos.getIsin()).isEqualTo(isin);
    assertThat(pos.getUnits()).isEqualTo(units);
    assertThat(pos.getQuotation()).isEqualTo(printedQuotation);
    assertThat(pos.getCurrencySecurity()).isEqualTo(securityCurrency);
    assertThat(pos.getCurrencyAccount()).isEqualTo(cashCurrency);
    assertThat(pos.getCurrencyExRate()).isEqualTo(rate);
    assertThat(pos.getTaxCost() == null ? 0 : pos.getTaxCost()).isCloseTo(taxes, within(0.000001));
    assertThat(pos.getCashaccountAmount()).isCloseTo(amount, within(0.000001));

    assertThat(pos.resolveQuotationDecimals()).isEqualTo(2);
    assertThat(pos.replaceRoundedQuotation(2)).isTrue();
    assertThat(pos.getQuotation()).isEqualTo(exactQuotation);
    pos.calcDiffCashaccountAmountWhenPossible();
    assertThat(pos.getDiffCashaccountAmount()).isZero();
  }

  @ParameterizedTest
  @CsvSource({ "Mär,3", "Mai,5", "Okt,10", "Dez,12" })
  void parsesGermanMonthAbbreviations(String month, int monthValue) throws Exception {
    ImportTransactionPos pos = parse(resource(USD_CHF + ".txt").replace("Sep-2026", month + "-2026"));
    assertThat(pos.getTransactionTime()).isEqualTo(LocalDateTime.of(2026, monthValue, 30, 0, 0));
    assertThat(pos.getExDate()).isEqualTo(LocalDate.of(2026, monthValue, 17));
    assertThat(pos.getTaxCost()).isCloseTo(46.19, within(0.000001));
  }

  @Test
  void rejectsCalculatedQuotationOutsideRoundingInterval() throws Exception {
    ImportTransactionPos pos = parse(resource(USD_CHF + ".txt").replace("0.833672 115.51", "0.833672 125.51"));
    assertThat(pos.replaceRoundedQuotation(2)).isFalse();
    assertThat(pos.getQuotation()).isEqualTo(0.54);
    assertThat(pos.reverseCalculateQuotation()).isGreaterThan(0.545);
    pos.calcDiffCashaccountAmountWhenPossible();
    assertThat(pos.getDiffCashaccountAmount()).isNotZero();
  }

  @ParameterizedTest
  @CsvSource(value = { "9", "-1", "x", "2,EURO=1" }, delimiter = ';')
  void rejectsInvalidQuotationDecimals(String value) throws Exception {
    ImportTransactionTemplate template = template(resource("template/paid_dividend_interest-PDF-20180101-de.tmpl")
        .replace("quotationDecimals=2", "quotationDecimals=" + value));
    assertThatThrownBy(
        () -> new TemplateConfigurationPDFasTXT(template, Locale.GERMAN).parseTemplateAndThrowError(true))
            .isInstanceOf(DataViolationException.class);
  }

  private ImportTransactionPos parse(String input) throws Exception {
    ImportTransactionTemplate template = template(resource("template/paid_dividend_interest-PDF-20180101-de.tmpl"));
    ImportTransactionTemplate usDividend = template(resource("template/paid_dividend-PDF-20260101-de.tmpl"));
    usDividend.setValidSince(LocalDate.of(2026, 1, 1));
    assertThat(usDividend.hasStorableTextLengths()).isTrue();
    new TemplateConfigurationPDFasTXT(template, Locale.forLanguageTag("de-CH")).parseTemplateAndThrowError(true);
    new TemplateConfigurationPDFasTXT(usDividend, Locale.forLanguageTag("de-CH")).parseTemplateAndThrowError(true);
    ParseFormInputPDFasTXT parser = new ParseFormInputPDFasTXT(input,
        ImportTransactionHelperPdf.readTemplates(List.of(template, usDividend), Locale.forLanguageTag("de-CH")));
    List<ImportProperties> result = parser.parseInput();
    assertThat(result).as("Parsed properties for %s", input).isNotNull().hasSize(1);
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
