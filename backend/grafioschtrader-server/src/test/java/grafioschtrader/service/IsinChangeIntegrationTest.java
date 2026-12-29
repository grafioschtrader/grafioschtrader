package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.validator.routines.checkdigit.ISINCheckDigit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import grafiosch.entities.Role;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.EntityLimitJpaRepository;
import grafiosch.repository.RoleJpaRepository;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.service.EntityLimitService;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.dto.IsinChangeApplyRequestDto;
import grafioschtrader.dto.IsinChangePreviewDto;
import grafioschtrader.dto.SecuritysplitDeleteAndCreateMultiple;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.exceptions.TransactionLimitExceededException;
import grafioschtrader.repository.CopyTenantService;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepositoryImpl;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.rest.SecurityActionResource;
import grafioschtrader.rest.SecuritysplitResource;
import grafioschtrader.task.exec.RebuildHolingAllTenantOrSingleTask;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.IsinChangePriceSource;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;

/**
 * ISIN changes on the migrated test schema, each scenario inside a rollback-only test transaction: a fund whose ISIN
 * changes from A to B on 2024-11-07 with 5 old for 1 new unit, and from B to C on 2026-11-19 with 2 for 1.
 */
@GTIntegrationTestContext
@Transactional
class IsinChangeIntegrationTest {
  private static final LocalDate STEP_1 = LocalDate.of(2024, 11, 7);
  private static final LocalDate STEP_2 = LocalDate.of(2026, 11, 19);

  @Autowired
  private EntityManager em;
  @Autowired
  private SecurityActionResource resource;
  @Autowired
  private SecuritysplitResource splitResource;
  @Autowired
  private RebuildHolingAllTenantOrSingleTask rebuild;
  @Autowired
  private SecuritysplitJpaRepository splits;
  @Autowired
  private SecurityActionJpaRepository actions;
  @Autowired
  private SecurityActionApplicationJpaRepository applications;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private HistoryquoteJpaRepository quotes;
  @Autowired
  private TaskDataChangeJpaRepository tasks;
  @Autowired
  private RoleJpaRepository roles;
  @Autowired
  private EntityLimitJpaRepository entityLimits;
  @Autowired
  private EntityLimitService limitService;
  @Autowired
  private CopyTenantService copyTenantService;
  @Autowired
  private SecurityActionHintService hintService;

  private User admin;
  private Security a;
  private Security b;
  private Security c;

  @BeforeEach
  void fixtures() throws Exception {
    admin = new User(1);
    admin.setIdUser(0);
    admin.setLocaleStr("en");
    admin.setRoles(List.of(roles.findByRolename(Role.ROLE_ADMIN)));
    var authentication = new UsernamePasswordAuthenticationToken("isin change admin", "",
        List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
    authentication.setDetails(admin);
    SecurityContextHolder.getContext().setAuthentication(authentication);
    a = equity("Chain A", "CH998765470", "CHF");
    b = equity("Chain B", "CH998765471", "CHF");
    c = equity("Chain C", "CH998765472", "CHF");
    quote(a, STEP_1, 10);
    quote(b, STEP_2, 60);
  }

  @AfterEach
  void clearAuthentication() {
    // The cached limit outlives the rolled back row
    limitService.evictUser(admin.getIdUser());
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Three accounts booked on A follow the chain to C and back; a booking entered on B stays on B")
  void chainOfTwoIsinChanges() throws Exception {
    Tenant tenant = testTenant();
    Account before = account(tenant, "Before step 1");
    Account between = account(tenant, "Between the steps");
    Account after = account(tenant, "After step 2");
    Account direct = account(tenant, "Direct on B");
    Map<Integer, String> booked = Map.of(
        booking(before, a, TransactionType.ACCUMULATE, 100, 8, LocalDate.of(2023, 1, 10)).getId(), "A",
        booking(between, a, TransactionType.ACCUMULATE, 100, 50, LocalDate.of(2025, 3, 4)).getId(), "A",
        booking(after, a, TransactionType.ACCUMULATE, 100, 120, LocalDate.of(2026, 11, 25)).getId(), "A");
    SecurityAction step1 = record(a, b, STEP_1, 5, 1);
    SecurityAction step2 = record(b, c, STEP_2, 2, 1);
    assertThat(step2.getAffectedCount()).as("the tenant holds only the predecessor").isEqualTo(1);
    assertThat(resource.getTree().getBody().affectedByCurrentTenant).contains(step1.getId(), step2.getId());
    assertViolation(() -> apply(step2), "gt.security.action.earlier.not.applied");

    apply(step1);
    assertThat(positions(tenant)).isEqualTo(
        Map.of("Before step 1/Chain B", 20.0, "Between the steps/Chain B", 100.0, "After step 2/Chain B", 100.0));
    int idDirect = booking(direct, b, TransactionType.ACCUMULATE, 40, 55, LocalDate.of(2025, 6, 2)).getId();
    int idDirectLate = booking(direct, b, TransactionType.ACCUMULATE, 7, 55, LocalDate.of(2026, 12, 1)).getId();
    apply(step2);
    assertThat(positions(tenant)).isEqualTo(Map.of("Before step 1/Chain C", 10.0, "Between the steps/Chain C", 50.0,
        "After step 2/Chain C", 100.0, "Direct on B/Chain C", 27.0));
    assertViolation(() -> resource.reverseSecurityAction(step1.getId()),
        "gt.security.action.isin.change.reverse.blocked.action");

    resource.reverseSecurityAction(step2.getId());
    assertThat(positions(tenant)).isEqualTo(Map.of("Before step 1/Chain B", 20.0, "Between the steps/Chain B", 100.0,
        "After step 2/Chain B", 100.0, "Direct on B/Chain B", 47.0));
    resource.reverseSecurityAction(step1.getId());
    assertThat(positions(tenant)).isEqualTo(Map.of("Before step 1/Chain A", 100.0, "Between the steps/Chain A", 100.0,
        "After step 2/Chain A", 100.0, "Direct on B/Chain B", 47.0));
    List<Transaction> rest = transactionsOf(tenant);
    assertThat(rest).extracting(Transaction::getId).containsExactlyInAnyOrderElementsOf(
        Stream.concat(booked.keySet().stream(), Stream.of(idDirect, idDirectLate)).toList());
    assertThat(rest).allMatch(t -> t.getIdSecurityActionApp() == null && t.getConnectedIdTransaction() == null);
    assertThat(moves(tenant)).isZero();
  }

  @ParameterizedTest(name = "ratio {0}, event split {1} days from the action: {2} old sold, {3} new bought")
  @CsvSource({ "true, , 100, 20", "true, 0, 20, 20", "false, 0, 20, 20", "false, , 100, 100", "true, 2, 100, 20" })
  void holdingsOfTheEventInEveryForm(boolean ratio, Integer splitDays, double sold, double bought) throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Event");
    booking(account, a, TransactionType.ACCUMULATE, 100, 8, STEP_1.minusYears(1));
    if (splitDays != null) {
      split(a, STEP_1.plusDays(splitDays), 5, 1);
      // The provider reports the event for the successor as well, which keeps the ticker
      split(b, STEP_1.plusDays(splitDays), 5, 1);
    }
    SecurityAction action = record(a, b, STEP_1, ratio ? 5 : null, ratio ? 1 : null);

    apply(action);
    em.flush();
    em.clear();
    assertThat(transactionsOf(tenant).stream().filter(t -> t.getIdSecurityActionApp() != null)
        .collect(Collectors.toMap(Transaction::getTransactionType, Transaction::getUnits)))
            .isEqualTo(Map.of(TransactionType.REDUCE, sold, TransactionType.ACCUMULATE, bought));
    rebuildHoldings(tenant);
    assertThat(openHoldings(tenant)).isEqualTo(Map.of("Chain B", bought));

    resource.reverseSecurityAction(action.getId());
    rebuildHoldings(tenant);
    assertThat(openHoldings(tenant)).containsOnlyKeys("Chain A");
    assertThat(transactionsOf(tenant)).singleElement().satisfies(t -> assertThat(t.getUnits()).isEqualTo(100));
  }

  @Test
  @DisplayName("The preview shows every account; a replaced transaction, a missing plan version and /apply are refused")
  void bookingNeedsTheConfirmedPreview() throws Exception {
    Tenant tenant = testTenant();
    Account held = account(tenant, "Held");
    Account later = account(tenant, "Bought later");
    booking(held, a, TransactionType.ACCUMULATE, 103, 8, STEP_1.minusYears(1));
    booking(held, a, TransactionType.ACCUMULATE, 7, 50, STEP_1.plusMonths(1));
    Transaction replaced = booking(later, a, TransactionType.ACCUMULATE, 30, 50, STEP_1.plusMonths(2));
    SecurityAction action = request(a, b, STEP_1, 5, 1);
    action.setFractionPrice(41.0);
    Integer id = resource.createSecurityAction(action, null, null, null).getBody().getId();

    IsinChangePreviewDto preview = resource.previewIsinChange(id);
    assertThat(preview.price()).isEqualTo(10.0);
    assertThat(preview.priceSource()).isEqualTo(IsinChangePriceSource.CLOSE_ON_ACTION_DATE);
    assertThat(preview.priceDate()).isEqualTo(STEP_1);
    assertThat(preview.movedTransactions()).isEqualTo(2);
    assertThat(preview.accounts()).containsExactly(
        new IsinChangePreviewDto.Account(held.security().getId(), "Held", "CHF", 103, 20.6, 0.6, 1030.0, 1, List.of(),
            IsinChangePreviewDto.Step.ISIN_CHANGE_BOOK),
        new IsinChangePreviewDto.Account(later.security().getId(), "Bought later", null, 0, 0, 0, null, 1, List.of(),
            IsinChangePreviewDto.Step.ISIN_CHANGE_MOVE));

    em.remove(replaced);
    booking(later, a, TransactionType.ACCUMULATE, 30, 50, STEP_1.plusMonths(2));
    em.flush();
    var outdated = new IsinChangeApplyRequestDto(preview.planVersion());
    assertViolation(() -> resource.applyIsinChange(id, outdated), "gt.security.action.isin.change.preview.stale");
    assertViolation(() -> resource.applyIsinChange(id, new IsinChangeApplyRequestDto(null)),
        "gt.security.action.isin.change.preview.stale");
    assertViolation(() -> resource.applySecurityAction(id, null), "gt.security.action.preview.required");
    assertThat(transactionsOf(tenant)).hasSize(3).allMatch(t -> t.getIdSecurityActionApp() == null);

    var applied = apply(id);
    assertThat(applied.getSecurityAction().getAppliedCount()).isEqualTo(1);
    assertThat(transactionsOf(tenant).stream().filter(t -> "System-Created".equals(t.getNote()))
        .map(Transaction::getCashaccountAmount)).containsExactlyInAnyOrder(1030.0, -1030.0, 24.6);
  }

  @Test
  @DisplayName("An own sale and purchase are linked with their amounts, stay after the reversal and are linked again")
  void linksAnOwnPair() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Own pair");
    booking(account, a, TransactionType.ACCUMULATE, 100, 8, STEP_1.minusYears(1));
    Transaction sale = booking(account, a, TransactionType.REDUCE, 100, 7.9, STEP_1.plusDays(1));
    Transaction purchase = booking(account, b, TransactionType.ACCUMULATE, 20, 39.5, STEP_1.plusDays(1));
    SecurityAction action = record(a, b, STEP_1, 5, 1);
    for (int round = 0; round < 2; round++) {
      assertThat(resource.previewIsinChange(action.getId()).accounts()).singleElement().satisfies(row -> {
        assertThat(row.step()).isEqualTo(IsinChangePreviewDto.Step.ISIN_CHANGE_LINK);
        assertThat(row.recognized()).extracting(c -> c.idTransaction()).containsExactly(sale.getId(), purchase.getId());
      });
      apply(action);
      assertThat(transactionsOf(tenant)).hasSize(3)
          .filteredOn(t -> t.getConnectedIdTransaction() != null && t.getIdSecurityActionApp() != null)
          .extracting(Transaction::getCashaccountAmount).containsExactlyInAnyOrder(790.0, -790.0);
      resource.reverseSecurityAction(action.getId());
      assertThat(transactionsOf(tenant)).hasSize(3)
          .allMatch(t -> t.getIdSecurityActionApp() == null && t.getConnectedIdTransaction() == null);
    }
  }

  @Test
  @DisplayName("The transaction limit counts a pair only for the accounts that still hold units, and nothing is written")
  void checksTheTransactionLimitBeforeWriting() throws Exception {
    Tenant tenant = testTenant();
    booking(account(tenant, "Held 1"), a, TransactionType.ACCUMULATE, 10, 8, STEP_1);
    booking(account(tenant, "Held 2"), a, TransactionType.ACCUMULATE, 5, 8, STEP_1);
    Account sold = account(tenant, "Sold");
    booking(sold, a, TransactionType.ACCUMULATE, 5, 8, STEP_1);
    booking(sold, a, TransactionType.REDUCE, 5, 8, STEP_1);
    booking(account(tenant, "Bought later"), a, TransactionType.ACCUMULATE, 10, 8, STEP_1.plusDays(1));
    SecurityAction action = record(a, b, STEP_1, 5, 1);
    limitTransactions(8);
    assertThatThrownBy(() -> apply(action)).isInstanceOf(TransactionLimitExceededException.class);
    assertThat(transactionsOf(tenant)).hasSize(5).allMatch(t -> t.getIdSecurityActionApp() == null);
    limitTransactions(9);
    apply(action);
    assertThat(transactionsOf(tenant)).hasSize(9);
  }

  private void limitTransactions(int maximum) {
    var key = LimitKeyConfig.KEY_TRANSACTION;
    entityLimits.findByLimitTypeAndEntityName(key.limitType().getValue(), key.entityName()).stream()
        .filter(limit -> key.equals(limit.getLimitKey()) && limit.getIdRole() == null && limit.getIdUser() == null)
        .findFirst().orElseThrow().setLimitValue(maximum);
    em.flush();
    limitService.evictUser(admin.getIdUser());
  }

  @Test
  @DisplayName("An independent split five years earlier counts: 100 bought, 1 to 2, 200 converted")
  void independentEarlierSplit() throws Exception {
    Tenant tenant = testTenant();
    booking(account(tenant, "Split"), a, TransactionType.ACCUMULATE, 100, 8, STEP_1.minusYears(6));
    split(a, STEP_1.minusYears(5), 1, 2);
    apply(record(a, b, STEP_1, 5, 1));
    assertThat(positions(tenant)).isEqualTo(Map.of("Split/Chain A", -100.0, "Split/Chain B", 40.0));
    rebuildHoldings(tenant);
    assertThat(openHoldings(tenant)).isEqualTo(Map.of("Chain B", 40.0));
  }

  @Test
  @DisplayName("One ISIN in two currencies: only the chosen instrument changes, and the currency stays")
  void recordsExactlyTheChosenInstrument() throws Exception {
    Security aInUsd = equity("Chain A in USD", "CH998765470", "USD");
    SecurityAction byIsin = request(a, b, STEP_1, 5, 1);
    byIsin.setSecurityOld(null);
    assertViolation(() -> resource.createSecurityAction(byIsin, null, null, null), "gt.security.action.old.ambiguous");
    SecurityAction otherIsin = request(a, c, STEP_1, 5, 1);
    otherIsin.setIsinOld(b.getIsin());
    assertViolation(() -> resource.createSecurityAction(otherIsin, null, null, null),
        "gt.security.action.old.mismatch");
    SecurityAction otherCurrency = request(aInUsd, b, STEP_1, 5, 1);
    otherCurrency.setSecurityNew(b);
    assertViolation(() -> resource.createSecurityAction(otherCurrency, null, null, null),
        "gt.security.action.successor.currency");

    SecurityAction saved = record(a, b, STEP_1, 5, 1);
    assertThat(saved.getSecurityOld().getId()).isEqualTo(a.getId());
    assertThat(saved.getSecurityNew().getId()).isEqualTo(b.getId());
    assertThat(actions.findIsinChangesOf(aInUsd.getId())).isEmpty();

    assertViolation(() -> record(a, c, STEP_2, null, null), "gt.security.action.successor.duplicate");
    SecurityAction merger = request(a, c, STEP_2, 1, 1);
    merger.setActionType(SecurityActionType.MERGER);
    merger.setSecurityNew(c);
    assertViolation(() -> resource.createSecurityAction(merger, null, null, null),
        "gt.security.action.successor.duplicate");
  }

  @Test
  @DisplayName("An ISIN change after a merger of the same security is refused")
  void refusesAnIsinChangeAfterAMerger() throws Exception {
    SecurityAction merger = request(a, c, STEP_1, 1, 1);
    merger.setActionType(SecurityActionType.MERGER);
    merger.setSecurityNew(c);
    resource.createSecurityAction(merger, null, null, null);
    assertViolation(() -> record(a, b, STEP_2, null, null), "gt.security.action.successor.duplicate");
  }

  @Test
  @DisplayName("A stored event split stays, one delivered later is added, the successor is not converted by it again")
  void importKeepsTheEventSplit() throws Exception {
    split(a, STEP_1, 5, 1);
    split(b, STEP_2, 2, 1);
    quote(b, STEP_1, 50);
    record(a, b, STEP_1, 5, 1);
    record(c, equity("Chain D", "CH998765473", "CHF"), STEP_2, 3, 1);
    Securitysplit other = new Securitysplit(a.getId(), STEP_1.minusYears(3), 1, 2, CreateType.CONNECTOR_CREATED);

    replaceConnectorSplits(a, List.of(other));
    assertThat(storedSplits(a)).as("stored event split no longer delivered").containsExactly("2021-11-07 1:2",
        "2024-11-07 5:1");
    replaceConnectorSplits(c,
        List.of(new Securitysplit(c.getId(), STEP_2.plusDays(1), 3, 1, CreateType.CONNECTOR_CREATED)));
    assertThat(storedSplits(c)).as("event split delivered only after recording").containsExactly("2026-11-20 3:1");
    assertThat(tasks.findAll()).as("older units of its holders are converted").anyMatch(
        task -> c.getId().equals(task.getIdEntity()) && task.getIdTask() == TaskTypeExtended.HOLDINGS_SECURITY_REBUILD);
    replaceConnectorSplits(b,
        List.of(new Securitysplit(b.getId(), STEP_1.plusDays(1), 5, 1, CreateType.CONNECTOR_CREATED),
            new Securitysplit(b.getId(), STEP_2, 2, 1, CreateType.CONNECTOR_CREATED)));
    assertThat(storedSplits(b)).as("the event of its own ISIN change does not convert the successor again")
        .containsExactly("2026-11-19 2:1");
  }

  @Test
  @DisplayName("Changed splits load the dividends anew, again after a recent split, and unchanged ones do not")
  void changedSplitsReloadTheDividends() throws Exception {
    a.setIdConnectorDividend("gt.datafeed.divvydiary");
    replaceConnectorSplits(a, List.of(new Securitysplit(a.getId(), STEP_1, 5, 1, CreateType.CONNECTOR_CREATED)));
    assertThat(dividendReloads(a)).as("an old split").isEqualTo(1);
    replaceConnectorSplits(a, List.of(new Securitysplit(a.getId(), STEP_1, 5, 1, CreateType.CONNECTOR_CREATED)));
    assertThat(dividendReloads(a)).as("the same split").isEqualTo(1);
    replaceConnectorSplits(a,
        List.of(new Securitysplit(a.getId(), LocalDate.now().minusDays(1), 2, 1, CreateType.CONNECTOR_CREATED)));
    assertThat(dividendReloads(a)).as("a split of yesterday").isEqualTo(3);
  }

  private long dividendReloads(Security security) {
    return tasks.findAll().stream().filter(task -> security.getId().equals(task.getIdEntity())
        && task.getIdTask() == TaskTypeExtended.SECURITY_DIVIDEND_UPDATE_FOR_SECURITY).count();
  }

  @Test
  @DisplayName("An event split delivered late is left out while the ISIN change is applied and added after its reversal")
  void importAddsNoEventSplitToAnAppliedChange() throws Exception {
    Tenant tenant = testTenant();
    booking(account(tenant, "Late split"), a, TransactionType.ACCUMULATE, 100, 8, STEP_1.minusYears(1));
    SecurityAction action = record(a, b, STEP_1, 5, 1);
    var delivered = List.of(new Securitysplit(a.getId(), STEP_1, 5, 1, CreateType.CONNECTOR_CREATED));
    apply(action);

    replaceConnectorSplits(a, delivered);
    assertThat(storedSplits(a)).isEmpty();
    rebuildHoldings(tenant);
    assertThat(openHoldings(tenant)).isEqualTo(Map.of("Chain B", 20.0));

    resource.reverseSecurityAction(action.getId());
    replaceConnectorSplits(a, delivered);
    assertThat(storedSplits(a)).containsExactly("2024-11-07 5:1");
    apply(action);
    rebuildHoldings(tenant);
    assertThat(openHoldings(tenant)).as("converted once").isEqualTo(Map.of("Chain B", 20.0));
  }

  @Test
  @DisplayName("Editor: 409 for a split imported meanwhile, no change of the event split while the change is applied")
  void editorNeitherLosesNorChangesSplits() throws Exception {
    Tenant tenant = testTenant();
    booking(account(tenant, "Editor"), a, TransactionType.ACCUMULATE, 100, 8, STEP_1.minusYears(1));
    Securitysplit event = split(a, STEP_1, 5, 1);
    Securitysplit wanted = new Securitysplit(a.getId(), STEP_1.minusYears(3), 1, 2, CreateType.ADD_MODIFIED_USER);
    assertThatThrownBy(() -> splits.deleteAndCreateMultiple(edit(a, List.of(), wanted))).isInstanceOfSatisfying(
        ResponseStatusException.class, e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    MockMvcBuilders.standaloneSetup(splitResource).build()
        .perform(post("/api/securitysplit").contentType(MediaType.APPLICATION_JSON).content(
            """
                {"idSecuritycurrency": %d, "securitysplitsRead": [], "securitysplits":
                 [{"createType": 5, "createModifyTime": "2026-12-22T08:00:00Z", "splitDate": "2021-11-07", "fromFactor": 1, "toFactor": 2}]}"""
                .formatted(a.getId())))
        .andExpect(status().isConflict()).andExpect(content().string(containsString("were changed in the meantime")));
    assertThat(storedSplits(a)).containsExactly("2024-11-07 5:1");

    SecurityAction action = record(a, b, STEP_1, 5, 1);
    apply(action);
    assertViolation(() -> splits.deleteAndCreateMultiple(edit(a, List.of(event))),
        "gt.security.action.event.split.applied");
    resource.reverseSecurityAction(action.getId());
    em.flush();
    splits.deleteAndCreateMultiple(edit(a, List.of(event)));
    assertThat(storedSplits(a)).isEmpty();
  }

  @Test
  @DisplayName("The copy of a tenant can be reversed like its source, because the moved transactions are copied")
  void copiesTheMovedTransactions() throws Exception {
    Tenant source = testTenant();
    Account account = account(source, "Copy");
    booking(account, a, TransactionType.ACCUMULATE, 100, 8, STEP_1.minusYears(1));
    booking(account, a, TransactionType.ACCUMULATE, 30, 50, STEP_1.plusMonths(2));
    SecurityAction action = record(a, b, STEP_1, 5, 1);
    apply(action);
    Tenant target = new Tenant("ISIN change copy", "CHF", 0, TenantKindType.MAIN, false);
    em.persist(target);
    em.flush();
    em.clear();
    User sourceUser = new User(source.getId());
    sourceUser.setIdUser(-1001);
    User targetUser = new User(target.getId());
    targetUser.setIdUser(-1002);

    copyTenantService.copyTenant(sourceUser, targetUser);
    em.flush();
    em.clear();
    assertThat(moves(target)).isEqualTo(1);
    admin.setIdTenant(target.getId());
    resource.reverseSecurityAction(action.getId());
    assertThat(positions(target)).isEqualTo(Map.of("Copy/Chain A", 130.0));
    assertThat(positions(source)).isEqualTo(Map.of("Copy/Chain B", 50.0));
  }

  private SecurityAction request(Security old, Security successor, LocalDate date, Integer from, Integer to) {
    SecurityAction request = new SecurityAction();
    request.setActionType(SecurityActionType.ISIN_CHANGE);
    request.setSecurityOld(old);
    request.setIsinOld(old.getIsin());
    request.setIsinNew(successor.getIsin());
    request.setActionDate(date);
    request.setFromFactor(from);
    request.setToFactor(to);
    return request;
  }

  private SecurityActionApplication apply(SecurityAction action) {
    return apply(action.getId());
  }

  /** Confirms the preview as it is, like a user who opens the dialog and applies at once. */
  private SecurityActionApplication apply(Integer idAction) {
    em.flush();
    return resource
        .applyIsinChange(idAction, new IsinChangeApplyRequestDto(resource.previewIsinChange(idAction).planVersion()))
        .getBody();
  }

  private SecurityAction record(Security old, Security successor, LocalDate date, Integer from, Integer to)
      throws Exception {
    SecurityAction saved = resource.createSecurityAction(request(old, successor, date, from, to), null, null, null)
        .getBody();
    em.flush();
    return saved;
  }

  private void replaceConnectorSplits(Security security, List<Securitysplit> read) {
    var importer = new SecuritysplitJpaRepositoryImpl();
    ReflectionTestUtils.setField(importer, "securityJpaRepository", securities);
    ReflectionTestUtils.setField(importer, "securitysplitJpaRepository", splits);
    ReflectionTestUtils.setField(importer, "securityActionJpaRepository", actions);
    ReflectionTestUtils.setField(importer, "securityActionApplicationJpaRepository", applications);
    ReflectionTestUtils.setField(importer, "historyquoteJpaRepository", quotes);
    ReflectionTestUtils.setField(importer, "taskDataChangeJpaRepository", tasks);
    ReflectionTestUtils.setField(importer, "securityActionHintService", hintService);
    ReflectionTestUtils.invokeMethod(importer, "replaceConnectorSplits", security.getId(), read);
    em.flush();
  }

  private static SecuritysplitDeleteAndCreateMultiple edit(Security security, List<Securitysplit> read,
      Securitysplit... wanted) {
    var request = new SecuritysplitDeleteAndCreateMultiple();
    request.idSecuritycurrency = security.getId();
    request.setSecuritysplitsRead(read.toArray(Securitysplit[]::new));
    request.setSecuritysplits(wanted);
    return request;
  }

  private Securitysplit split(Security security, LocalDate date, int from, int to) {
    Securitysplit split = new Securitysplit(security.getId(), date, from, to, CreateType.CONNECTOR_CREATED);
    split.setCreateModifyTime(LocalDateTime.now());
    em.persist(split);
    em.flush();
    return split;
  }

  private List<String> storedSplits(Security security) {
    return splits.findByIdSecuritycurrencyOrderBySplitDateAsc(security.getId()).stream()
        .map(s -> s.getSplitDate() + " " + s.getFromFactor() + ":" + s.getToFactor()).toList();
  }

  private void quote(Security security, LocalDate date, double close) {
    em.persist(new Historyquote(security.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, date, close));
  }

  private List<Transaction> transactionsOf(Tenant tenant) {
    em.flush();
    em.clear();
    return em.createQuery("SELECT t FROM Transaction t WHERE t.idTenant = ?1", Transaction.class)
        .setParameter(1, tenant.getId()).getResultList();
  }

  /** Booked units per account and security, without a position of zero. */
  private Map<String, Double> positions(Tenant tenant) {
    Map<Integer, String> accounts = em
        .createQuery("SELECT s FROM Securityaccount s WHERE s.idTenant = ?1", Securityaccount.class)
        .setParameter(1, tenant.getId()).getResultList().stream()
        .collect(Collectors.toMap(Securityaccount::getId, Securityaccount::getName));
    Map<String, Double> positions = transactionsOf(tenant).stream().collect(
        Collectors.groupingBy(t -> accounts.get(t.getIdSecurityaccount()) + "/" + t.getSecurity().getName(), Collectors
            .summingDouble(t -> t.getTransactionType() == TransactionType.ACCUMULATE ? t.getUnits() : -t.getUnits())));
    positions.values().removeIf(units -> units == 0);
    return positions;
  }

  private void rebuildHoldings(Tenant tenant) {
    em.flush();
    em.clear();
    rebuild.doWork(new TaskDataChange(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), tenant.getId(), Tenant.class.getSimpleName()));
    em.flush();
  }

  /** Units per security of the holdings that are still open. */
  private Map<String, Double> openHoldings(Tenant tenant) {
    List<?> rows = em.createNativeQuery("""
        SELECT s.name, h.holdings FROM hold_securityaccount_security h
        JOIN security s ON s.id_securitycurrency = h.id_securitycurrency
        WHERE h.id_tenant = ?1 AND h.to_hold_date IS NULL AND h.holdings <> 0""").setParameter(1, tenant.getId())
        .getResultList();
    return rows.stream().map(Object[].class::cast)
        .collect(Collectors.toMap(r -> (String) r[0], r -> ((Number) r[1]).doubleValue()));
  }

  private long moves(Tenant tenant) {
    em.flush();
    return ((Number) em.createNativeQuery("""
        SELECT COUNT(*) FROM security_action_app_move m
        JOIN security_action_application a ON a.id_security_action_app = m.id_security_action_app
        JOIN transaction t ON t.id_transaction = m.id_transaction AND t.id_tenant = a.id_tenant
        WHERE a.id_tenant = ?1""").setParameter(1, tenant.getId()).getSingleResult()).longValue();
  }

  private Tenant testTenant() {
    Tenant tenant = new Tenant("ISIN change bookings", "CHF", 0, TenantKindType.MAIN, false);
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

  private Security equity(String name, String isinBase, String currency) throws Exception {
    Assetclass assetClass = em.createQuery("""
        SELECT a FROM Assetclass a WHERE a.categoryType = :type AND a.specialInvestmentInstrument = :instrument
        ORDER BY a.idAssetClass
        """, Assetclass.class).setParameter("type", AssetclassType.EQUITIES.getValue())
        .setParameter("instrument", SpecialInvestmentInstruments.DIRECT_INVESTMENT.getValue()).setMaxResults(1)
        .getSingleResult();
    Stockexchange exchange = em
        .createQuery("SELECT s FROM Stockexchange s ORDER BY s.idStockexchange", Stockexchange.class).setMaxResults(1)
        .getSingleResult();
    Security security = new Security(name, currency, assetClass, exchange, STEP_1.minusYears(10), STEP_2.plusYears(50),
        null, "CHAIN", isinBase + new ISINCheckDigit().calculate(isinBase));
    security.setLeverageFactor(1);
    security.setCreatedBy(0);
    em.persist(security);
    return security;
  }

  private static void assertViolation(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String key) {
    assertThatThrownBy(action).isInstanceOfSatisfying(DataViolationException.class,
        e -> assertThat(e.getDataViolation().getFirst().getMessageKey()).isEqualTo(key));
  }
}
