package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.apache.commons.validator.routines.checkdigit.ISINCheckDigit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.dto.MergerApplyRequestDto;
import grafioschtrader.dto.MergerApplyRequestDto.AccountDecision;
import grafioschtrader.dto.MergerPreviewDto;
import grafioschtrader.dto.MergerPreviewDto.Decision;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.gtnet.handler.impl.SecurityLookupHandler;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.gtnet.model.msg.SecurityLookupMsg;
import grafioschtrader.repository.HoldCashaccountBalanceJpaRepository;
import grafioschtrader.repository.HoldSecurityaccountSecurityJpaRepository;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.rest.SecurityActionResource;
import grafioschtrader.task.exec.RebuildHolingAllTenantOrSingleTask;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.MergerTaxTreatmentDe;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import tools.jackson.databind.ObjectMapper;

/**
 * A merger on the migrated test schema, each scenario inside a rollback-only test transaction: 100 old shares in CHF,
 * 26.79 CHF and 97 successor shares per 1250 old shares, the fraction settled at 240, the successor close 240.
 */
@GTIntegrationTestContext
@Transactional
class MergerApplyIntegrationTest {
  private static final LocalDate MERGER_DATE = LocalDate.of(2026, 3, 2);
  private static final String SYSTEM_CREATED = "System-Created";

  @Autowired
  private EntityManager em;
  @Autowired
  private SecurityActionResource resource;
  @Autowired
  private TransactionJpaRepository transactions;
  @Autowired
  private SecurityActionApplicationJpaRepository applications;
  @Autowired
  private RebuildHolingAllTenantOrSingleTask rebuild;
  @Autowired
  private HoldCashaccountBalanceJpaRepository balance;
  @Autowired
  private HoldSecurityaccountSecurityJpaRepository holdings;
  @Autowired
  private SecurityLookupHandler lookupHandler;
  @Autowired
  private ObjectMapper mapper;

  private User admin;
  private Security old;
  private Security successor;

  @BeforeEach
  void fixtures() throws Exception {
    admin = new User(1);
    admin.setIdUser(0);
    admin.setLocaleStr("en");
    var authentication = new UsernamePasswordAuthenticationToken("merger admin", "",
        List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
    authentication.setDetails(admin);
    SecurityContextHolder.getContext().setAuthentication(authentication);
    old = equity("Merger old", "CH998765460");
    successor = equity("Merger successor", "CH998765461");
    em.persist(old);
    em.persist(successor);
    em.persist(new Historyquote(successor.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, MERGER_DATE, 240));
  }

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Book, rebuild, reverse without a leftover and reapply on the same application row")
  void booksReversesAndReappliesOnTheSameRow() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Merger book");
    booking(account, old, TransactionType.ACCUMULATE, 100, 30, MERGER_DATE.minusMonths(6));
    SecurityAction action = record();
    assertThat(action.getAffectedCount()).isEqualTo(1);
    assertThat(action.isPairPriceMissing()).isFalse();

    MergerPreviewDto preview = resource.previewMerger(action.getId());
    assertThat(preview.successorClose()).isEqualTo(240.0);
    assertThat(preview.accounts()).singleElement().satisfies(row -> {
      assertThat(row.units()).isEqualTo(100);
      assertThat(row.cashPart()).isEqualTo(2679.0);
      assertThat(row.saleAmount()).isEqualTo(4541.4);
      assertThat(row.purchaseAmount()).isEqualTo(-1862.4);
      assertThat(row.fractionAmount()).isEqualTo(182.4);
      assertThat(row.decision()).isEqualTo(Decision.BOOK);
    });
    SecurityActionApplication applied = resource.applyMerger(action.getId(), decide(preview, Decision.BOOK)).getBody();
    assertThat(applied.getBookedAccounts()).isEqualTo(1);
    List<Transaction> legs = transactions.findByIdSecurityActionApp(applied.getId());
    assertThat(legs).hasSize(3).allMatch(t -> SYSTEM_CREATED.equals(t.getNote()));
    assertThat(legs.stream().mapToDouble(Transaction::getCashaccountAmount).sum()).isCloseTo(2861.4, within(1e-9));
    Transaction sale = legs.stream().filter(t -> t.getSecurity().getId().equals(old.getId())).findFirst().orElseThrow();
    assertThat(sale.getConnectedIdTransaction()).isEqualTo(applied.getIdTransactionBuy());

    em.flush();
    em.clear();
    rebuild.doWork(new TaskDataChange(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), tenant.getId(), Tenant.class.getSimpleName()));
    em.flush();
    assertThat(balance.countConsistencyDefects(1e-6)).noneMatch(d -> d.getIdTenant().equals(tenant.getId()));
    assertThat(holdings.countConsistencyDefects(1e-6)).noneMatch(d -> d.getIdTenant().equals(tenant.getId()));

    resource.reverseSecurityAction(action.getId());
    em.flush();
    assertThat(transactions.findByIdTenantAndIdSecurity(tenant.getId(), successor.getId())).isEmpty();
    assertThat(transactions.findByIdTenantAndIdSecurity(tenant.getId(), old.getId()))
        .noneMatch(t -> SYSTEM_CREATED.equals(t.getNote()));

    var reapplied = resource.applyMerger(action.getId(), decide(resource.previewMerger(action.getId()), Decision.BOOK))
        .getBody();
    assertThat(reapplied.getId()).isEqualTo(applied.getId());
    assertThat(applications.findBySecurityAction_IdSecurityActionAndIdTenant(action.getId(), tenant.getId()))
        .hasValueSatisfying(a -> assertThat(a.isReversed()).isFalse());
  }

  @Test
  @DisplayName("A changed trading currency of the same ISIN moves the units at equal value and leaves the cash untouched")
  void changesTheTradingCurrencyOfTheSameIsin() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Merger currency");
    Security eurLine = equity("Currency change", "CH998765462");
    eurLine.setCurrency("EUR");
    Security chfLine = equity("Currency change", "CH998765462");
    em.persist(eurLine);
    em.persist(chfLine);
    em.persist(new Historyquote(chfLine.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, MERGER_DATE, 76.04));
    booking(account, eurLine, TransactionType.ACCUMULATE, 100, 70, MERGER_DATE.minusMonths(6));
    Security requested = new Security();
    requested.setCurrency("CHF");
    SecurityAction request = new SecurityAction();
    request.setActionType(SecurityActionType.MERGER);
    request.setSecurityOld(eurLine);
    request.setSecurityNew(requested);
    request.setIsinNew(eurLine.getIsin());
    request.setActionDate(MERGER_DATE);
    request.setFromFactor(1);
    request.setToFactor(1);
    SecurityAction action = resource.createSecurityAction(request, null, null, null).getBody();
    assertThat(action.getSecurityNew().getId()).isEqualTo(chfLine.getId());

    var applied = resource.applyMerger(action.getId(), decide(resource.previewMerger(action.getId()), Decision.BOOK))
        .getBody();
    List<Transaction> legs = transactions.findByIdSecurityActionApp(applied.getId());
    assertThat(legs).hasSize(2);
    Transaction sale = legs.stream().filter(t -> t.getSecurity().getId().equals(eurLine.getId())).findFirst()
        .orElseThrow();
    Transaction purchase = legs.stream().filter(t -> t.getSecurity().getId().equals(chfLine.getId())).findFirst()
        .orElseThrow();
    assertThat(sale.getCashaccountAmount()).isEqualTo(7604.0);
    assertThat(purchase.getCashaccountAmount()).isEqualTo(-7604.0);
    assertThat(purchase.getUnits()).isEqualTo(100);
    assertThat(purchase.getQuotation()).isEqualTo(76.04);
    assertThat(sale.getQuotation() * sale.getCurrencyExRate()).isCloseTo(76.04, within(1e-6));
  }

  @Test
  @DisplayName("Own sale and purchase are linked and keep amount, price and note after the reversal")
  void linksTheUserPairAndReleasesItOnReversal() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Merger link");
    booking(account, old, TransactionType.ACCUMULATE, 100, 30, MERGER_DATE.minusMonths(6));
    Transaction ownSale = booking(account, old, TransactionType.REDUCE, 100, 28.61, MERGER_DATE);
    ownSale.setNote("Bank statement");
    Transaction ownPurchase = booking(account, successor, TransactionType.ACCUMULATE, 7, 240, MERGER_DATE);
    SecurityAction action = record();

    MergerPreviewDto preview = resource.previewMerger(action.getId());
    assertThat(preview.accounts()).singleElement().satisfies(row -> {
      assertThat(row.decision()).isEqualTo(Decision.LINK);
      assertThat(row.linkSale()).isEqualTo(ownSale.getId());
      assertThat(row.linkPurchase()).isEqualTo(ownPurchase.getId());
    });
    var applied = resource.applyMerger(action.getId(), decide(preview, Decision.LINK)).getBody();
    em.flush();
    em.clear();
    assertThat(em.find(Transaction.class, ownSale.getId()).getConnectedIdTransaction()).isEqualTo(ownPurchase.getId());
    assertThat(transactions.findByIdSecurityActionApp(applied.getId())).hasSize(2);

    resource.reverseSecurityAction(action.getId());
    em.flush();
    em.clear();
    Transaction released = em.find(Transaction.class, ownSale.getId());
    assertThat(released.getIdSecurityActionApp()).isNull();
    assertThat(released.getConnectedIdTransaction()).isNull();
    assertThat(released.getCashaccountAmount()).isEqualTo(2861.0);
    assertThat(released.getQuotation()).isEqualTo(28.61);
    assertThat(released.getNote()).isEqualTo("Bank statement");
    assertThat(em.find(Transaction.class, ownPurchase.getId()).getConnectedIdTransaction()).isNull();

    MergerPreviewDto again = resource.previewMerger(action.getId());
    assertThat(again.accounts()).singleElement().satisfies(row -> assertThat(row.decision()).isEqualTo(Decision.LINK));
    var relinked = resource.applyMerger(action.getId(), decide(again, Decision.LINK)).getBody();
    assertThat(transactions.findByIdSecurityActionApp(relinked.getId())).extracting(Transaction::getId)
        .containsExactlyInAnyOrder(ownSale.getId(), ownPurchase.getId());
  }

  @Test
  @DisplayName("Booking an account that already sold the old shares on the merger day is refused")
  void refusesToBookOverAnOwnSale() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Merger partial sale");
    booking(account, old, TransactionType.ACCUMULATE, 100, 30, MERGER_DATE.minusMonths(6));
    booking(account, old, TransactionType.REDUCE, 40, 45, MERGER_DATE);
    SecurityAction action = record();

    MergerPreviewDto preview = resource.previewMerger(action.getId());
    assertThat(preview.accounts()).singleElement()
        .satisfies(row -> assertThat(row.decision()).isEqualTo(Decision.SKIP));
    assertViolation(() -> resource.applyMerger(action.getId(), decide(preview, Decision.BOOK)),
        "gt.security.action.merger.book.recorded");
  }

  @Test
  @DisplayName("An outdated plan version is refused")
  void refusesAStalePreview() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Merger stale");
    booking(account, old, TransactionType.ACCUMULATE, 100, 30, MERGER_DATE.minusMonths(6));
    SecurityAction action = record();
    Integer idAccount = account.security().getId();

    assertViolation(
        () -> resource.applyMerger(action.getId(),
            new MergerApplyRequestDto("outdated", List.of(new AccountDecision(idAccount, Decision.BOOK)))),
        "gt.security.action.merger.preview.stale");
  }

  @Test
  @DisplayName("Reversing is refused once the delivered successor shares were sold")
  void refusesTheReversalAfterTheSuccessorWasSold() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Merger dependent");
    booking(account, old, TransactionType.ACCUMULATE, 100, 30, MERGER_DATE.minusMonths(6));
    SecurityAction action = record();
    resource.applyMerger(action.getId(), decide(resource.previewMerger(action.getId()), Decision.BOOK));
    booking(account, successor, TransactionType.REDUCE, 7, 250, MERGER_DATE.plusDays(5));

    assertViolation(() -> resource.reverseSecurityAction(action.getId()),
        "gt.security.action.merger.reverse.dependent");
  }

  @Test
  @DisplayName("After an application only the tax treatment and the note can be corrected")
  void correctsOnlyTheTreatmentAfterAnApplication() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Merger correction");
    booking(account, old, TransactionType.ACCUMULATE, 100, 30, MERGER_DATE.minusMonths(6));
    SecurityAction action = record();
    resource.applyMerger(action.getId(), decide(resource.previewMerger(action.getId()), Decision.BOOK));
    em.flush();
    em.clear();

    SecurityAction stored = em.find(SecurityAction.class, action.getId());
    SecurityAction treatment = mapper.readValue(mapper.writeValueAsString(stored), SecurityAction.class);
    treatment.setMergerTaxTreatmentDe(MergerTaxTreatmentDe.SHARE_SWAP);
    assertThat(resource.correctSpinOff(action.getId(), treatment).getMergerTaxTreatmentDe())
        .isEqualTo(MergerTaxTreatmentDe.SHARE_SWAP);
    SecurityAction cash = mapper.readValue(mapper.writeValueAsString(stored), SecurityAction.class);
    cash.setCashAmount(27.0);
    assertViolation(() -> resource.correctSpinOff(action.getId(), cash), "gt.security.action.immutable");
  }

  @Test
  @DisplayName("The GTNet lookup answer carries the merger in its own list, not in the security actions")
  void lookupAnswerCarriesTheMergerApart() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Merger lookup");
    booking(account, old, TransactionType.ACCUMULATE, 100, 30, MERGER_DATE.minusMonths(6));
    record();
    em.flush();

    List<SecurityGtnetLookupDTO> answer = ReflectionTestUtils.invokeMethod(lookupHandler, "findLocalSecurities",
        new SecurityLookupMsg(old.getIsin(), "CHF", null), null);
    assertThat(answer).singleElement().satisfies(dto -> {
      assertThat(dto.getSecurityActions()).isEmpty();
      assertThat(dto.getMergers()).singleElement().satisfies(m -> {
        assertThat(m.isinNew()).isEqualTo(successor.getIsin());
        assertThat(m.cashAmount()).isEqualTo(26.79);
        assertThat(List.of(m.fromFactor(), m.toFactor())).containsExactly(1250, 97);
      });
    });
  }

  private SecurityAction record() throws Exception {
    SecurityAction request = new SecurityAction();
    request.setActionType(SecurityActionType.MERGER);
    request.setSecurityOld(old);
    request.setSecurityNew(successor);
    request.setIsinNew(successor.getIsin());
    request.setActionDate(MERGER_DATE);
    request.setFromFactor(1250);
    request.setToFactor(97);
    request.setCashAmount(26.79);
    request.setFractionPrice(240.0);
    return resource.createSecurityAction(request, null, null, null).getBody();
  }

  private static MergerApplyRequestDto decide(MergerPreviewDto preview, Decision decision) {
    return new MergerApplyRequestDto(preview.planVersion(),
        preview.accounts().stream().map(row -> new AccountDecision(row.idSecurityaccount(), decision)).toList());
  }

  private Tenant testTenant() {
    Tenant tenant = new Tenant("Merger bookings", "CHF", 0, TenantKindType.MAIN, false);
    em.persist(tenant);
    admin.setIdTenant(tenant.getId());
    return tenant;
  }

  private record Account(Securityaccount security, Cashaccount cash) {
  }

  private Account account(Tenant tenant, String name) {
    Portfolio portfolio = new Portfolio(tenant.getId(), name, "CHF");
    em.persist(portfolio);
    Cashaccount cash = new Cashaccount(name + " CHF", 0.0, "CHF", portfolio);
    cash.setIdTenant(tenant.getId());
    cash.setBorrowingRate(0.0);
    em.persist(cash);
    Securityaccount security = new Securityaccount(name, portfolio);
    security.setIdTenant(tenant.getId());
    security.setTradingPlatformPlan(em.createQuery("SELECT p FROM TradingPlatformPlan p", TradingPlatformPlan.class)
        .setMaxResults(1).getSingleResult());
    em.persist(security);
    return new Account(security, cash);
  }

  private Transaction booking(Account account, Security security, TransactionType type, double units, double price,
      LocalDate date) {
    double amount = units * price * (type == TransactionType.REDUCE ? 1 : -1);
    Transaction t = new Transaction(account.security().getId(), account.cash(), security, amount, units, price, type,
        null, null, null, date.atStartOfDay(), null, null, null, null);
    t.setIdTenant(account.security().getIdTenant());
    em.persist(t);
    return t;
  }

  private Security equity(String name, String isinBase) throws Exception {
    Assetclass assetClass = em.createQuery("""
        SELECT a FROM Assetclass a WHERE a.categoryType = :type AND a.specialInvestmentInstrument = :instrument
        ORDER BY a.idAssetClass
        """, Assetclass.class).setParameter("type", AssetclassType.EQUITIES.getValue())
        .setParameter("instrument", SpecialInvestmentInstruments.DIRECT_INVESTMENT.getValue()).setMaxResults(1)
        .getSingleResult();
    Stockexchange exchange = em
        .createQuery("SELECT s FROM Stockexchange s ORDER BY s.idStockexchange", Stockexchange.class).setMaxResults(1)
        .getSingleResult();
    String isin = isinBase + new ISINCheckDigit().calculate(isinBase);
    Security security = new Security(name, "CHF", assetClass, exchange, MERGER_DATE.minusYears(1),
        MERGER_DATE.plusYears(50), null, "MRGR", isin);
    security.setLeverageFactor(1);
    security.setCreatedBy(0);
    return security;
  }

  private static void assertViolation(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String key) {
    assertThatThrownBy(action).isInstanceOfSatisfying(DataViolationException.class,
        e -> assertThat(e.getDataViolation().getFirst().getMessageKey()).isEqualTo(key));
  }
}
