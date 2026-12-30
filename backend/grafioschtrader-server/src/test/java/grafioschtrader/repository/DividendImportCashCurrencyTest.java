package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.User;
import grafiosch.service.EntityLimitService;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.ImportTransactionHead;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Transaction;
import grafioschtrader.platform.TransactionImportHelper;
import grafioschtrader.platformimport.pdf.ImportTransactionHelperPdf;
import grafioschtrader.platformimport.pdf.ParseFormInputPDFasTXT;
import grafioschtrader.types.ImportKnownOtherFlags;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TransactionType;

/** Replays a DKK payout for a holding traded in EUR through the PDF parser and import preparation. */
@DisplayName("Dividend import converts to cash currency and resolves ISIN independently of holdings")
class DividendImportCashCurrencyTest {
  private final ImportTransactionPosJpaRepositoryImpl repository = new ImportTransactionPosJpaRepositoryImpl();
  private final HoldSecurityaccountSecurityJpaRepository holdings = mock(
      HoldSecurityaccountSecurityJpaRepository.class);
  private final SecurityJpaRepository securities = mock(SecurityJpaRepository.class);
  private final ImportTransactionHead head = new ImportTransactionHead();
  private final Security dkk = security(4131, "DKK");
  private final Security eur = security(4226, "EUR");
  private ImportTransactionPos pos;

  @BeforeEach
  void prepareParsedDividend() throws Exception {
    ReflectionTestUtils.setField(repository, "holdSecurityaccountSecurityJpaRepository", holdings);
    ReflectionTestUtils.setField(repository, "securityJpaRepository", securities);
    Securityaccount account = new Securityaccount();
    account.setIdSecuritycashAccount(28);
    head.setSecurityaccount(account);
    head.setIdTenant(7);
    ImportTransactionTemplate template = new ImportTransactionTemplate();
    template.setTemplateAsTxt(resource("template/paid_dividend_interest-PDF-20260101-de.tmpl"));
    template.setValidSince(LocalDate.of(2026, 1, 1));
    ParseFormInputPDFasTXT parser = new ParseFormInputPDFasTXT(resource("doc-as-text/20260808_dividende.txt"),
        ImportTransactionHelperPdf.readTemplates(List.of(template), Locale.GERMAN));
    pos = ImportTransactionPos.createFromImportPropertiesSecurity(parser.parseInput());
    pos.setIdTenant(7);
    Cashaccount cashaccount = new Cashaccount();
    cashaccount.setCurrency("EUR");
    cashaccount.setIdTenant(7);
    pos.setCashaccount(cashaccount);
    when(securities.findByIsinAndCurrency("DK0062498333", "DKK")).thenReturn(dkk);
    when(securities.findByIsinAndCurrency("DK0062498333", "EUR")).thenReturn(eur);
    TransactionImportHelper.setSecurityToImportWhenPossible(pos, null, securities);
    repository.setCheckReadyForSingleTransaction(pos);
    assertThat(pos.getSecurity()).isSameAs(dkk);
    assertThat(pos.isReadyForTransaction()).isTrue();
  }

  @AfterEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void convertsDividendAndTaxAndResolvesIsinInCashCurrencyWithoutHoldings() {
    repository.addPossibleExchangeRateForDividend(head, pos);
    assertThat(pos.getSecurity()).isSameAs(eur);
    assertThat(pos.getUnits()).isEqualTo(500.0);
    assertThat(pos.getQuotation()).isEqualTo(0.50169139);
    assertThat(pos.getTaxCost()).isEqualTo(67.73);
    assertThat(pos.getCashaccountAmount()).isEqualTo(183.12);
    assertThat(pos.getCurrencySecurity()).isEqualTo("EUR");
    assertThat(pos.getCurrencyExRate()).isNull();
    assertThat(pos.getDiffCashaccountAmount()).isZero();
    assertThat(pos.isReadyForTransaction()).isTrue();
    repository.addPossibleExchangeRateForDividend(head, pos);
    assertThat(pos.getQuotation()).isEqualTo(0.50169139);
    assertThat(pos.getTaxCost()).isEqualTo(67.73);
    verify(securities).findByIsinAndCurrency("DK0062498333", "EUR");
    verifyNoInteractions(holdings);
  }

  @Test
  void convertsBothZoetisTaxesWithInverseDocumentRateAndClearsExchangeRate() throws Exception {
    ImportTransactionTemplate template = new ImportTransactionTemplate();
    template.setTemplateAsTxt(resource("template/paid_dividend_interest-PDF-20260101-de.tmpl"));
    template.setValidSince(LocalDate.of(2026, 1, 1));
    ParseFormInputPDFasTXT parser = new ParseFormInputPDFasTXT(resource("doc-as-text/20260901_dividende.txt"),
        ImportTransactionHelperPdf.readTemplates(List.of(template), Locale.GERMAN));
    ImportTransactionPos zoetis = ImportTransactionPos.createFromImportPropertiesSecurity(parser.parseInput());
    Security usdSecurity = security(5001, "USD");
    Security eurSecurity = security(5002, "EUR");
    usdSecurity.setIsin("US98978V1035");
    eurSecurity.setIsin("US98978V1035");
    when(securities.findByIsinAndCurrency("US98978V1035", "USD")).thenReturn(usdSecurity);
    when(securities.findByIsinAndCurrency("US98978V1035", "EUR")).thenReturn(eurSecurity);
    zoetis.setCashaccount(pos.getCashaccount());
    TransactionImportHelper.setSecurityToImportWhenPossible(zoetis, null, securities);
    repository.setCheckReadyForSingleTransaction(zoetis);
    repository.addPossibleExchangeRateForDividend(head, zoetis);
    assertThat(zoetis.getSecurity()).isSameAs(eurSecurity);
    assertThat(zoetis.getQuotation()).isEqualTo(0.45687253);
    assertThat(zoetis.getTaxCost()).isEqualTo(30.15);
    assertThat(zoetis.getCashaccountAmount()).isEqualTo(70.36);
    assertThat(zoetis.getCurrencySecurity()).isEqualTo("EUR");
    assertThat(zoetis.getCurrencyExRate()).isNull();
    assertThat(zoetis.getDiffCashaccountAmount()).isZero();
    assertThat(zoetis.isReadyForTransaction()).isTrue();
    verifyNoInteractions(holdings);
  }

  @Test
  void reconcilesNetConvertedUsdToEurDividendWithComponentRoundingResidual() throws Exception {
    Security eurSecurity = directEquitySecurity(4301, "US98978V1035", "EUR");
    when(securities.findByIsin("US98978V1035")).thenReturn(List.of(eurSecurity));
    when(securities.findByIsinAndCurrency("US98978V1035", "EUR")).thenReturn(eurSecurity);

    ImportTransactionPos zoetis = parseCornerDividend("doc-as-text/20261201_dividende_USD_to_EUR.txt");
    zoetis.setCashaccount(pos.getCashaccount());
    TransactionImportHelper.setSecurityToImportWhenPossible(zoetis, null, securities);
    assertThat(zoetis.getKnownOtherFlags()).contains(ImportKnownOtherFlags.SECURITY_CURRENCY_MISMATCH);

    repository.setCheckReadyForSingleTransaction(zoetis);
    repository.addPossibleExchangeRateForDividend(head, zoetis);

    assertThat(zoetis.getSecurity()).isSameAs(eurSecurity);
    assertThat(zoetis.getQuotation()).isEqualTo(0.48818182);
    assertThat(zoetis.getTaxCost()).isEqualTo(32.22);
    assertThat(zoetis.getCashaccountAmount()).isEqualTo(75.18);
    assertThat(zoetis.getCurrencySecurity()).isEqualTo("EUR");
    assertThat(zoetis.getCurrencyExRate()).isNull();
    assertThat(zoetis.getKnownOtherFlags()).doesNotContain(ImportKnownOtherFlags.SECURITY_CURRENCY_MISMATCH);
    assertThat(zoetis.getDiffCashaccountAmount()).isZero();
    assertThat(zoetis.isReadyForTransaction()).isTrue();

    Transaction transaction = new Transaction(28, zoetis.getCashaccount(), zoetis.getSecurity(),
        zoetis.getCalcCashaccountAmount(), zoetis.getUnits(), zoetis.getQuotation(), zoetis.getTransactionType(),
        zoetis.getTaxCost(), zoetis.getTransactionCost(), zoetis.getAccruedInterest(), zoetis.getTransactionTime(),
        zoetis.getCurrencyExRate(), null, zoetis.getExDate(), zoetis.getTaxableInterest());
    assertThatCode(() -> transaction.validateCashaccountAmount(null, 2)).doesNotThrowAnyException();
    assertThat(transaction.getCashaccountAmount()).isEqualTo(75.18);
    assertThat(transaction.getCashaccountRoundingDiff()).isNull();

    ImportTransactionPos tampered = parseCornerDividend("doc-as-text/20261201_dividende_USD_to_EUR.txt");
    tampered.setCashaccount(pos.getCashaccount());
    tampered.setCashaccountAmount(75.19);
    TransactionImportHelper.setSecurityToImportWhenPossible(tampered, null, securities);
    repository.setCheckReadyForSingleTransaction(tampered);
    repository.addPossibleExchangeRateForDividend(head, tampered);
    assertThat(tampered.getCurrencySecurity()).isEqualTo("USD");
    assertThat(tampered.getQuotation()).isEqualTo(0.53);
  }

  @Test
  void retriesFailedPersistedDividendPositionAndClearsTransactionError() {
    Security eurSecurity = directEquitySecurity(4301, "US98978V1035", "EUR");
    stubImportWriteCollaborators(eurSecurity);
    ImportTransactionPos persisted = failedZoetisImportPosition(eurSecurity);

    var result = repository.createAndSaveTransactionsFromImpPos(new ArrayList<>(List.of(persisted)), null);

    assertThat(result.savedImpPosAndTransactions).hasSize(1);
    Transaction savedTx = result.savedImpPosAndTransactions.getFirst().transaction;
    assertThat(savedTx.getCashaccountAmount()).isEqualTo(75.18);
    assertThat(savedTx.getQuotation()).isEqualTo(0.48818182);
    assertThat(savedTx.getTaxCost()).isEqualTo(32.22);
    assertThat(savedTx.getCurrencyExRate()).isNull();
    assertThat(savedTx.getIdCurrencypair()).isNull();
    assertThat(persisted.getIdTransaction()).isEqualTo(999001);
    assertThat(persisted.getTransactionError()).isNull();
    assertThat(persisted.getCurrencySecurity()).isEqualTo("EUR");
  }

  private void stubImportWriteCollaborators(Security eurSecurity) {
    ImportTransactionHeadJpaRepository headRepo = mock(ImportTransactionHeadJpaRepository.class);
    ImportTransactionPosJpaRepository posRepo = mock(ImportTransactionPosJpaRepository.class);
    TransactionJpaRepository txRepo = mock(TransactionJpaRepository.class);
    EntityLimitService limitService = mock(EntityLimitService.class);
    TransactionTemplate txTemplate = mock(TransactionTemplate.class);
    ReflectionTestUtils.setField(repository, "importTransactionHeadJpaRepository", headRepo);
    ReflectionTestUtils.setField(repository, "importTransactionPosJpaRepository", posRepo);
    ReflectionTestUtils.setField(repository, "transactionJpaRepository", txRepo);
    ReflectionTestUtils.setField(repository, "entityLimitService", limitService);
    ReflectionTestUtils.setField(repository, "transactionTemplate", txTemplate);

    User user = new User();
    user.setIdTenant(7);
    UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken("u", "p");
    auth.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(auth);

    head.setIdTransactionHead(1131);
    when(headRepo.findByIdTransactionHeadAndIdTenant(1131, 7)).thenReturn(head);
    when(limitService.resolve(any(), any())).thenReturn(Optional.empty());
    when(posRepo.getIdTransactionPosWithPossibleTransactionByIdTransactionPos(List.of(38988)))
        .thenReturn(new Integer[0][0]);
    when(posRepo.save(any(ImportTransactionPos.class))).thenAnswer(inv -> inv.getArgument(0));
    when(txTemplate.execute(any())).thenAnswer(inv -> {
      TransactionCallback<?> callback = inv.getArgument(0);
      return callback.doInTransaction(mock(TransactionStatus.class));
    });
    when(securities.findByIsinAndCurrency("US98978V1035", "EUR")).thenReturn(eurSecurity);
    when(txRepo.saveOnlyAttributesFormImport(any(Transaction.class), any())).thenAnswer(inv -> {
      Transaction tx = inv.getArgument(0);
      tx.validateCashaccountAmount(null, 2);
      tx.setIdTransaction(999001);
      return tx;
    });
  }

  private ImportTransactionPos failedZoetisImportPosition(Security eurSecurity) {
    ImportTransactionPos persisted = new ImportTransactionPos();
    persisted.setIdTransactionPos(38988);
    persisted.setIdTransactionHead(1131);
    persisted.setIdTenant(7);
    persisted.setTransactionType(TransactionType.DIVIDEND.getValue());
    persisted.setTransactionTime(LocalDateTime.of(2026, 12, 1, 0, 0));
    persisted.setCashaccount(pos.getCashaccount());
    persisted.setCurrencyAccount("EUR");
    persisted.setCurrencySecurity("USD");
    persisted.setIsin("US98978V1035");
    persisted.setSecurity(eurSecurity);
    persisted.setCurrencyExRate(0.9210426940);
    persisted.setUnits(220.0);
    persisted.setQuotation(0.53);
    persisted.setTaxCost(34.98, null, false);
    persisted.setCashaccountAmount(75.18);
    persisted.setReadyForTransaction(true);
    persisted.setKnownOtherFlags(EnumSet.of(ImportKnownOtherFlags.SECURITY_CURRENCY_MISMATCH,
        ImportKnownOtherFlags.CAN_BASE_CURRENCY_MAYBE_INVERSE));
    persisted.setTransactionError("Kontobuchung: Kontobuchung - Berechnet 81.62 erhalten 75.18 (75.18)!\n");
    return persisted;
  }

  @Test
  void conversionDoesNotHideACashDifference() {
    pos.setCashaccountAmount(184.12);
    repository.addPossibleExchangeRateForDividend(head, pos);
    assertUnconverted();
  }

  @Test
  void missingOrInvalidRatesAndBookedPositionsAreNotConverted() {
    for (Double rate : new Double[] { null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY }) {
      pos.setCurrencyExRate(rate);
      repository.addPossibleExchangeRateForDividend(head, pos);
      assertUnconverted();
    }
    pos.setCurrencyExRate(0.13378437);
    pos.setIdTransaction(123);
    repository.addPossibleExchangeRateForDividend(head, pos);
    assertUnconverted();
  }

  @Test
  void costsAlreadyInCashCurrencyAreNotConvertedAgain() {
    pos.setCurrencyCost("EUR");
    pos.setTaxCost(67.73, null, false);
    pos.setTransactionCost(1.25);
    pos.setCashaccountAmount(181.87);
    repository.addPossibleExchangeRateForDividend(head, pos);
    assertThat(pos.getSecurity()).isSameAs(eur);
    assertThat(pos.getTaxCost()).isEqualTo(67.73);
    assertThat(pos.getTransactionCost()).isEqualTo(1.25);
    assertThat(pos.getCurrencyCost()).isEqualTo("EUR");
    assertThat(pos.getDiffCashaccountAmount()).isZero();
  }

  private void assertUnconverted() {
    assertThat(pos.getSecurity()).isSameAs(dkk);
    assertThat(pos.getQuotation()).isEqualTo(3.75);
    assertThat(pos.getTaxCost()).isEqualTo(506.25);
  }

  private ImportTransactionPos parseCornerDividend(String docName) throws Exception {
    ImportTransactionTemplate template = new ImportTransactionTemplate();
    template.setTemplateAsTxt(resource("template/paid_dividend_interest-PDF-20260101-de.tmpl"));
    template.setValidSince(LocalDate.of(2026, 1, 1));
    ParseFormInputPDFasTXT parser = new ParseFormInputPDFasTXT(resource(docName),
        ImportTransactionHelperPdf.readTemplates(List.of(template), Locale.GERMAN));
    return ImportTransactionPos.createFromImportPropertiesSecurity(parser.parseInput());
  }

  private Security directEquitySecurity(int id, String isin, String currency) {
    Assetclass assetclass = new Assetclass();
    assetclass.setSpecialInvestmentInstrument(SpecialInvestmentInstruments.DIRECT_INVESTMENT);
    Security security = new Security();
    security.setIdSecuritycurrency(id);
    security.setIsin(isin);
    security.setCurrency(currency);
    security.setAssetClass(assetclass);
    return security;
  }

  private Security security(int id, String currency) {
    Security security = new Security();
    security.setIdSecuritycurrency(id);
    security.setIsin("DK0062498333");
    security.setCurrency(currency);
    return security;
  }

  private String resource(String name) throws Exception {
    try (var input = getClass().getResourceAsStream("/cornertrader/" + name)) {
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
