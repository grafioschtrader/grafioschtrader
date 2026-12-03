package grafioschtrader.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.ClientClock;
import grafiosch.dto.LimitKey;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.service.EntityLimitService;
import grafioschtrader.algo.SimulationDateBounds;
import grafioschtrader.algo.SimulationPreviewDto;
import grafioschtrader.algo.SimulationTenantCreateDTO;
import grafioschtrader.algo.SimulationTenantInfo;
import grafioschtrader.algo.strategy.model.alerts.AlertConfigAdapter;
import grafioschtrader.algo.strategy.model.exposure.ExposureSignalBinding;
import grafioschtrader.algo.strategy.model.exposure.ExposureSignalConfig;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.dto.IMinMaxDateHistoryquote;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.SecaccountTradingPeriod;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.Transaction;
import grafioschtrader.entities.Watchlist;
import grafioschtrader.instrument.SecurityCalcService;
import grafioschtrader.service.AlgoAlertScopeResolver;
import grafioschtrader.service.AlgoExposureScopeResolver;
import grafioschtrader.service.AlgoHistoricalValuationService;
import grafioschtrader.service.AlgoMeanReversionEvaluationService;
import grafioschtrader.service.AlgoReplayCustodyService;
import grafioschtrader.types.SecurityActionRole;
import grafioschtrader.types.SimulationInitializationMode;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Service for managing simulation tenants created from AlgoTop strategies. Handles creation, listing, and deletion of
 * simulation environments.
 */
@Service
@Transactional(rollbackFor = Exception.class)
public class SimulationTenantService {

  @Autowired
  private SimulationCleanupRepository cleanup;
  @Autowired
  private AlgoHistoricalValuationService valuation;
  @Autowired
  private SimulationSourceRepository source;
  @Autowired
  private TransactionJpaRepository transactions;
  @Autowired
  private HoldSecurityaccountSecurityJpaRepository securityHoldings;
  @Autowired
  private HoldCashaccountBalanceJpaRepository cashHoldings;
  @Autowired
  private HoldCashaccountDepositJpaRepository deposits;

  @PersistenceContext
  private EntityManager em;

  @Autowired
  private EntityLimitService entityLimitService;
  @Autowired
  private grafioschtrader.service.AlgoTopReadinessService readinessService;

  @Autowired
  private grafioschtrader.service.SimulationRunActivityService runActivity;

  @Autowired
  private TenantJpaRepository tenantJpaRepository;

  @Autowired
  private AlgoTopJpaRepository algoTopJpaRepository;

  @Autowired
  private AlgoAssetclassJpaRepository algoAssetclassJpaRepository;

  @Autowired
  private AlgoSecurityJpaRepository algoSecurityJpaRepository;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private AlgoAlertScopeResolver alertScopeResolver;

  @Autowired
  private AlgoExposureScopeResolver exposureScopeResolver;

  @Autowired
  private MessageSource messageSource;

  @Autowired
  private AlgoSimulationResultJpaRepository simulationResults;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private SecurityActionApplicationJpaRepository securityActionApplicationJpaRepository;

  /**
   * Creates a simulation tenant from the given AlgoTop strategy. Copies portfolios, security accounts, and cash
   * accounts from the user's main tenant - with manual cash only the cash accounts that were given a balance, the
   * portfolios they belong to and the security accounts of those portfolios, completed with a zero balance by the
   * account that settles the custody fees of such a security account. Establishes a dated opening ledger and
   * reconstructs its holdings before committing the environment.
   *
   * @param dto the creation request containing AlgoTop ID, copy mode, and optional cash balances
   * @return the created simulation Tenant
   */
  public Tenant createSimulationTenant(SimulationTenantCreateDTO dto) throws Exception {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Integer mainIdTenant = user.getActualIdTenant();

    Tenant mainTenant = em.find(Tenant.class, mainIdTenant, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
    validateRequest(dto, mainIdTenant);
    Optional<Integer> maxAllowedOpt = entityLimitService.resolve(user, LimitKeyConfig.KEY_SIMULATION_TENANT);
    if (maxAllowedOpt.isPresent() && tenantJpaRepository.countByIdParentTenant(mainIdTenant) >= maxAllowedOpt.get()) {
      throw new DataViolationException("id.algo.top", "simulation.max.exceeded", new Object[] { maxAllowedOpt.get() });
    }
    AlgoTop algoTop = algoTopJpaRepository.findById(dto.getIdAlgoTop()).orElseThrow();
    SimulationPreviewDto preview = requireCreatablePreview(dto);
    CopySource copy = prepareCopy(user, algoTop, dto, preview);

    Tenant simTenant = new Tenant(dto.getTenantName(), mainTenant.getCurrency(), user.getIdUser(),
        TenantKindType.SIMULATION_COPY, mainTenant.isExcludeDivTax());
    simTenant.setIdParentTenant(mainIdTenant);
    // The constructor does not take it over; the overrides of the portfolios travel with the copied portfolios
    simTenant.setCostBasisMethod(mainTenant.getCostBasisMethod());
    simTenant.setIdAlgoTop(dto.getIdAlgoTop());
    simTenant.setSimulationStartDate(dto.getSimulationStartDate());
    simTenant.setSimulationInitializationMode(dto.getInitializationMode());
    simTenant = tenantJpaRepository.save(simTenant);
    em.flush();
    return buildEnvironment(simTenant.getIdTenant(), dto, copy, preview);
  }

  /**
   * Changes an environment that exists already. Its name can always be changed. The opening definition - date, mode,
   * balances and liquidation assignments - only as long as no replay was run on it: a replay result describes the
   * opening it was computed from, and nothing would show that it no longer matches. A changed definition rebuilds the
   * environment completely under its existing ID, exactly as creating it would, so a preview of the request shows what
   * the environment will contain afterwards.
   *
   * @param idSimTenant the environment to change
   * @param dto         the complete definition as the dialog submits it; its strategy must be the one of the
   *                    environment
   * @return the changed environment
   */
  public Tenant updateSimulationTenant(Integer idSimTenant, SimulationTenantCreateDTO dto) throws Exception {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Integer mainIdTenant = user.getActualIdTenant();
    // Home before environment, the order creation, deletion and replay preparation use.
    em.find(Tenant.class, mainIdTenant, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
    Tenant simTenant = requireOwnedEnvironment(idSimTenant, mainIdTenant);
    if (runActivity.isActive(idSimTenant))
      throw new DataViolationException("id.tenant", "gt.simulation.edit.run.active", null);
    em.find(Tenant.class, idSimTenant, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
    if (dto.getIdAlgoTop() == null || !dto.getIdAlgoTop().equals(simTenant.getIdAlgoTop()))
      throw openingInvalid();
    if (simulationResults.findByIdTenant(idSimTenant).isPresent())
      return renameReplayedEnvironment(simTenant, dto, mainIdTenant);

    AlgoTop algoTop = algoTopJpaRepository.findById(dto.getIdAlgoTop()).orElseThrow();
    SimulationPreviewDto preview = requireCreatablePreview(dto);
    CopySource copy = prepareCopy(user, algoTop, dto, preview);
    // The cleanup deletes with plain SQL; pending writes of the persistence context must reach the database before it,
    // and none of its managed rows may survive it.
    em.flush();
    cleanup.deleteTenantData(idSimTenant);
    em.clear();
    simTenant = tenantJpaRepository.findById(idSimTenant).orElseThrow();
    simTenant.setTenantName(dto.getTenantName());
    simTenant.setSimulationStartDate(dto.getSimulationStartDate());
    simTenant.setSimulationInitializationMode(dto.getInitializationMode());
    tenantJpaRepository.save(simTenant);
    em.flush();
    return buildEnvironment(idSimTenant, dto, copy, preview);
  }

  /**
   * Renames an environment a replay was already run on. Its opening definition is fixed from then on, so a request that
   * changes the date, the mode or a manual cash balance is refused rather than silently reduced to the name.
   *
   * @param simTenant    the environment, locked by the caller
   * @param dto          the submitted definition
   * @param mainIdTenant the main tenant, whose cash accounts key the balances of the request
   * @return the renamed environment
   */
  private Tenant renameReplayedEnvironment(Tenant simTenant, SimulationTenantCreateDTO dto, Integer mainIdTenant) {
    boolean openingChanged = !Objects.equals(dto.getSimulationStartDate(), simTenant.getSimulationStartDate())
        || dto.getInitializationMode() != simTenant.getSimulationInitializationMode()
        || simTenant.getSimulationInitializationMode() == SimulationInitializationMode.MANUAL_CASH
            && !openingBalancesBySource(simTenant.getId(), mainIdTenant, simTenant.getSimulationStartDate())
                .equals(dto.getCashBalances() == null ? Map.of() : dto.getCashBalances());
    if (openingChanged)
      throw AlgoHistoricalValuationService.invalid(AlgoHistoricalValuationService.FIELD_SIMULATION_START_DATE,
          "gt.simulation.edit.replayed", "");
    if (dto.getTenantName() == null || dto.getTenantName().isBlank() || dto.getTenantName().length() > 25)
      throw openingInvalid();
    simTenant.setTenantName(dto.getTenantName());
    return tenantJpaRepository.save(simTenant);
  }

  /**
   * Computes the preview of a request that is about to be written and refuses it when the preview still holds an error
   * or a position without a destination account.
   *
   * @param dto the creation or change request
   * @return the preview the environment is built from
   */
  private SimulationPreviewDto requireCreatablePreview(SimulationTenantCreateDTO dto) {
    SimulationPreviewDto preview = previewSimulation(dto);
    if (!preview.errors.isEmpty() || !preview.unresolvedPositions.isEmpty())
      throw AlgoHistoricalValuationService.invalid(AlgoHistoricalValuationService.FIELD_SIMULATION_START_DATE,
          "simulation.opening.unresolved", String.join(", ", preview.errors));
    return preview;
  }

  /**
   * Fills an environment whose tenant row exists but which holds no data: copies portfolios, security accounts, cash
   * accounts and the strategy's watchlist, establishes the dated opening ledger and reconstructs its holdings.
   *
   * @param simIdTenant the environment
   * @param dto         the opening definition
   * @param copy        the source rows, already checked against the limits
   * @param preview     the opening balances per source cash account
   * @return the environment, read afresh after the holdings were rebuilt
   */
  private Tenant buildEnvironment(Integer simIdTenant, SimulationTenantCreateDTO dto, CopySource copy,
      SimulationPreviewDto preview) throws Exception {
    // 5. Copy portfolios
    Map<Integer, Portfolio> portfolioMap = copyPortfolios(copy.portfolios(), simIdTenant);

    // 6. Copy security accounts
    Map<Integer, Securityaccount> securityAccountMap = copySecurityAccounts(copy.securityaccounts(), simIdTenant,
        portfolioMap);

    // 7. Copy cash accounts
    Map<Integer, Cashaccount> cashAccountMap = copyCashAccounts(copy.cashaccounts(), simIdTenant, portfolioMap,
        securityAccountMap);

    // 8. Copy the watchlist referenced by the AlgoTop strategy
    copyWatchlistForAlgoTop(copy.watchlist(), copy.members(), simIdTenant);

    if (dto.getInitializationMode() == SimulationInitializationMode.COPY_PORTFOLIO) {
      copyTransactionsUpToDate(copy.transactions(), simIdTenant, securityAccountMap, cashAccountMap);
    } else {
      Map<Integer, Double> opening = preview.accounts.stream().collect(Collectors
          .toMap(SimulationPreviewDto.AccountBalance::idCashaccount, SimulationPreviewDto.AccountBalance::balance));
      createDepositTransactions(simIdTenant, cashAccountMap, opening, dto.getSimulationStartDate());
    }
    em.flush();
    em.clear();
    Tenant simTenant = tenantJpaRepository.findById(simIdTenant).orElseThrow();
    securityHoldings.createSecurityHoldingsEntireByTenant(simIdTenant);
    cashHoldings.createCashaccountBalanceEntireByTenant(simIdTenant);
    deposits.createCashaccountDepositTimeFrameByTenant(simIdTenant);
    return simTenant;
  }

  /** Retains exactly the rows checked against the new environment's budget for the subsequent copy. */
  private record CopySource(List<Portfolio> portfolios, List<Securityaccount> securityaccounts,
      List<Cashaccount> cashaccounts, Watchlist watchlist, List<Securitycurrency<?>> members,
      List<Transaction> transactions) {
  }

  /** Checks every copied quantity before the first write; existing main-tenant rows consume no target budget. */
  private CopySource prepareCopy(User user, AlgoTop top, SimulationTenantCreateDTO dto, SimulationPreviewDto preview) {
    Integer mainIdTenant = user.getActualIdTenant();
    Watchlist watchlist = top.getIdWatchlist() == null ? null : em.find(Watchlist.class, top.getIdWatchlist());
    if (top.getIdWatchlist() != null && (watchlist == null || !mainIdTenant.equals(watchlist.getIdTenant())))
      throw openingInvalid();
    CopySource copy = new CopySource(source.portfolios(mainIdTenant), source.securityaccounts(mainIdTenant),
        source.cashaccounts(mainIdTenant), watchlist,
        watchlist == null ? List.of() : new ArrayList<>(watchlist.getSecuritycurrencyList()),
        dto.getInitializationMode() == SimulationInitializationMode.COPY_PORTFOLIO
            ? source.transactions(mainIdTenant, dto.getSimulationStartDate().plusDays(1))
            : List.of());
    // The preview holds the accounts the user chose and the settlement accounts it added to them.
    if (dto.getInitializationMode() == SimulationInitializationMode.MANUAL_CASH)
      copy = manualCashScope(copy, preview.accounts.stream().map(SimulationPreviewDto.AccountBalance::idCashaccount)
          .collect(Collectors.toSet()));
    checkCopyLimit(user, LimitKeyConfig.KEY_PORTFOLIO, copy.portfolios().size(), "gt.simulation.copy.limit.portfolios");
    checkCopyLimit(user, LimitKeyConfig.KEY_SECURITY_ACCOUNT, copy.securityaccounts().size(),
        "gt.simulation.copy.limit.securityaccounts");
    checkCopyLimit(user, LimitKeyConfig.KEY_CASH_ACCOUNT, copy.cashaccounts().size(),
        "gt.simulation.copy.limit.cashaccounts");
    checkCopyLimit(user, LimitKeyConfig.KEY_WATCHLIST, watchlist == null ? 0 : 1,
        "gt.simulation.copy.limit.watchlists");
    checkCopyLimit(user, LimitKeyConfig.KEY_WATCHLIST_LENGTH, copy.members().size(),
        "gt.simulation.copy.limit.watchlist.length");
    checkCopyLimit(user, LimitKeyConfig.KEY_SECURITIES_CURRENCIES, copy.members().size(),
        "gt.simulation.copy.limit.watchlist.total");
    long openingRows = dto.getInitializationMode() == SimulationInitializationMode.COPY_PORTFOLIO
        ? copy.transactions().size()
        : preview.accounts.stream().filter(account -> account.balance() != 0.0).count();
    checkCopyLimit(user, LimitKeyConfig.KEY_TRANSACTION, openingRows, "gt.simulation.copy.limit.transactions");
    return copy;
  }

  /**
   * Narrows the copy to what a manual-cash environment is built from: the cash accounts that were given a balance, zero
   * included, the portfolios holding them and the security accounts of those portfolios. A portfolio without a chosen
   * cash account could never settle a trade of the replay, so it is left out together with its security accounts.
   * Applied before the limit checks, so that only rows actually written consume budget.
   *
   * @param copy          the complete account structure of the main tenant
   * @param chosenCashIds the cash accounts named in the request
   * @return the same copy restricted to the chosen accounts and their portfolios
   */
  private static CopySource manualCashScope(CopySource copy, Set<Integer> chosenCashIds) {
    List<Cashaccount> cashaccounts = copy.cashaccounts().stream().filter(ca -> chosenCashIds.contains(ca.getId()))
        .toList();
    Set<Integer> portfolioIds = cashaccounts.stream().map(ca -> ca.getPortfolio().getIdPortfolio())
        .collect(Collectors.toSet());
    return new CopySource(copy.portfolios().stream().filter(p -> portfolioIds.contains(p.getIdPortfolio())).toList(),
        copy.securityaccounts().stream().filter(sa -> portfolioIds.contains(sa.getPortfolio().getIdPortfolio()))
            .toList(),
        cashaccounts, copy.watchlist(), copy.members(), copy.transactions());
  }

  /**
   * Finds the cash accounts that settle the custody fees of a security account a manual-cash environment will contain,
   * but that the user gave no balance. Only the portfolios of the chosen accounts are copied, so only their security
   * accounts are examined. They are taken over with a zero balance, which is enough: before each charge the replay
   * transfers the missing amount from the other cash accounts of the environment.
   *
   * @param chosen           the cash accounts the user gave a balance
   * @param cashaccounts     all cash accounts of the main tenant
   * @param securityaccounts all security accounts of the main tenant
   * @param opening          the opening date of the environment
   * @return the cash accounts to add, each mapped to the name of the security account whose fees it settles
   */
  private static Map<Integer, String> missingSettlementAccounts(Set<Integer> chosen, List<Cashaccount> cashaccounts,
      List<Securityaccount> securityaccounts, LocalDate opening) {
    Set<Integer> portfolioIds = cashaccounts.stream().filter(ca -> chosen.contains(ca.getId()))
        .map(ca -> ca.getPortfolio().getIdPortfolio()).collect(Collectors.toSet());
    LocalDate end = ClientClock.today().minusDays(1);
    Set<Integer> included = new TreeSet<>(chosen);
    Map<Integer, String> added = new LinkedHashMap<>();
    for (Securityaccount account : securityaccounts) {
      if (!portfolioIds.contains(account.getPortfolio().getIdPortfolio()))
        continue;
      AlgoReplayCustodyService.missingSettlementAccount(account, cashaccounts, included, opening, end).ifPresent(id -> {
        included.add(id);
        added.put(id, account.getName());
      });
    }
    return added;
  }

  /**
   * Reports, before anything is created, what would stop the first replay of the environment at its custody fees. The
   * check is the one a replay start performs, applied to the accounts the environment will contain.
   *
   * @param result           the preview receiving the warning
   * @param cashaccounts     the cash accounts the environment will contain
   * @param securityaccounts all security accounts of the main tenant; those of portfolios without a copied cash account
   *                         are left out, as the copy leaves them out
   * @param opening          the opening date of the environment
   */
  private void addCustodyWarning(SimulationPreviewDto result, List<Cashaccount> cashaccounts,
      List<Securityaccount> securityaccounts, LocalDate opening) {
    Set<Integer> portfolioIds = cashaccounts.stream().map(ca -> ca.getPortfolio().getIdPortfolio())
        .collect(Collectors.toSet());
    var copied = securityaccounts.stream().filter(sa -> portfolioIds.contains(sa.getPortfolio().getIdPortfolio()))
        .toList();
    AlgoReplayCustodyService.settlementProblem(copied, cashaccounts, opening, ClientClock.today().minusDays(1))
        .ifPresent(problem -> result.warnings.add(messageSource.getMessage("gt.simulation.custody.warning",
            new Object[] { problem }, grafioschtrader.service.AlgoTopReadinessService.currentLocale())));
  }

  private void checkCopyLimit(User user, LimitKey key, long rows, String messageKey) {
    entityLimitService.resolve(user, key).ifPresent(limit -> {
      if (rows > limit)
        throw new DataViolationException("id.algo.top", messageKey, new Object[] { rows, limit });
    });
  }

  /** Validates the complete request in the service so alternate callers cannot bypass the REST validator. */
  private void validateRequest(SimulationTenantCreateDTO dto, Integer mainIdTenant) {
    AlgoHistoricalValuationService.validateDate(dto.getSimulationStartDate(),
        AlgoHistoricalValuationService.FIELD_SIMULATION_START_DATE);
    if (dto.getInitializationMode() == null || dto.getTenantName() == null || dto.getTenantName().isBlank()
        || dto.getTenantName().length() > 25 || dto.getIdAlgoTop() == null)
      throw openingInvalid();
    AlgoTop top = algoTopJpaRepository.findById(dto.getIdAlgoTop()).orElse(null);
    if (top == null || !mainIdTenant.equals(top.getIdTenant()))
      throw new DataViolationException("id.algo.top", "simulation.algotop.not.found", null);
    // An environment of a strategy that cannot run would only ever produce failed replays.
    readinessService.requireReadyForReplay(top, grafioschtrader.service.AlgoTopReadinessService.currentLocale());
    if (top.getReferenceDate() != null) {
      LocalDate requiredDate = top.getReferenceDate().plusDays(1);
      if (!requiredDate.equals(dto.getSimulationStartDate()))
        throw AlgoHistoricalValuationService.invalid(AlgoHistoricalValuationService.FIELD_SIMULATION_START_DATE,
            "simulation.portfolio.start.date", requiredDate);
      if (dto.getInitializationMode() == SimulationInitializationMode.MANUAL_CASH)
        throw AlgoHistoricalValuationService.invalid(AlgoHistoricalValuationService.FIELD_INITIALIZATION_MODE,
            "simulation.portfolio.manual.cash", "");
    }
    // Manual cash copies only the accounts given a balance, so an empty request would open an environment that
    // cannot hold any money at all.
    if (dto.getInitializationMode() == SimulationInitializationMode.MANUAL_CASH
        && (dto.getCashBalances() == null || dto.getCashBalances().isEmpty()))
      throw AlgoHistoricalValuationService.invalid(AlgoHistoricalValuationService.FIELD_INITIALIZATION_MODE,
          "gt.simulation.manual.cash.empty", "");
    if (dto.getCashBalances() != null && !dto.getCashBalances().isEmpty()
        && dto.getInitializationMode() != SimulationInitializationMode.MANUAL_CASH)
      throw AlgoHistoricalValuationService.invalid(AlgoHistoricalValuationService.FIELD_INITIALIZATION_MODE,
          "simulation.opening.invalid", "");
    if (dto.getLiquidationAssignments() != null && !dto.getLiquidationAssignments().isEmpty()
        && dto.getInitializationMode() != SimulationInitializationMode.LIQUIDATE_TO_CASH)
      throw AlgoHistoricalValuationService.invalid(AlgoHistoricalValuationService.FIELD_INITIALIZATION_MODE,
          "simulation.opening.invalid", "");
    validateOpeningDateHasSourceHistory(dto, mainIdTenant);
  }

  /**
   * Both modes that read the source portfolio need a day the source tenant actually reached. Before the first
   * transaction there are no holdings and no cash, so the environment would start empty in a way the user did not ask
   * for - the same rule the allocation applies to its reference date. Manual cash copies no transaction, only the
   * chosen accounts, and is therefore unbounded.
   *
   * @param dto          the creation request
   * @param mainIdTenant the tenant the opening state is read from
   */
  private void validateOpeningDateHasSourceHistory(SimulationTenantCreateDTO dto, Integer mainIdTenant) {
    if (dto.getInitializationMode() == SimulationInitializationMode.MANUAL_CASH) {
      return;
    }
    LocalDate firstDate = source.firstTransactionDate(mainIdTenant);
    if (firstDate == null || dto.getSimulationStartDate().isBefore(firstDate)) {
      throw AlgoHistoricalValuationService.invalid(AlgoHistoricalValuationService.FIELD_SIMULATION_START_DATE,
          "algo.reference.date.before.first.transaction", firstDate);
    }
  }

  /** The opening definition is wrong in a way that points at no single field of the dialog. */
  private static DataViolationException openingInvalid() {
    return AlgoHistoricalValuationService.invalid(AlgoHistoricalValuationService.FIELD_SIMULATION_START_DATE,
        "simulation.opening.invalid", "");
  }

  /**
   * Computes account-currency balances without writing a tenant, transaction or historical quote, and reports what the
   * user should know before creating: with manual cash the settlement accounts of custody fees that are added with a
   * zero balance, and in every mode what would stop the first replay at its custody fees.
   *
   * @param dto the creation request as the dialog would submit it
   * @return the accounts of the environment with their opening balances, the unresolved positions, the errors that
   *         prevent the creation and the warnings that do not
   */
  public SimulationPreviewDto previewSimulation(SimulationTenantCreateDTO dto) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Integer mainIdTenant = user.getActualIdTenant();
    validateRequest(dto, mainIdTenant);
    var accounts = source.cashaccounts(mainIdTenant);
    var securityaccounts = source.securityaccounts(mainIdTenant);
    Map<Integer, Cashaccount> byId = accounts.stream().collect(Collectors.toMap(Cashaccount::getId, a -> a));
    Map<Integer, Double> opening = new HashMap<>();
    accounts.forEach(a -> opening.put(a.getId(), 0.0));
    SimulationPreviewDto result = new SimulationPreviewDto();
    Map<Integer, String> added = Map.of();
    Set<Integer> included = byId.keySet();
    if (dto.getInitializationMode() == SimulationInitializationMode.MANUAL_CASH) {
      dto.getCashBalances().forEach((id, amount) -> {
        if (!byId.containsKey(id) || amount == null || !Double.isFinite(amount) || amount < 0)
          throw openingInvalid();
        opening.put(id, amount);
      });
      added = missingSettlementAccounts(dto.getCashBalances().keySet(), accounts, securityaccounts,
          dto.getSimulationStartDate());
      // Manual cash opens only the accounts it names and the settlement accounts added to them.
      included = new TreeSet<>(dto.getCashBalances().keySet());
      included.addAll(added.keySet());
    } else if (dto.getInitializationMode() == SimulationInitializationMode.LIQUIDATE_TO_CASH) {
      previewLiquidation(dto, mainIdTenant, byId, securityaccounts, opening, result);
    } else {
      source.transactions(mainIdTenant, dto.getSimulationStartDate().plusDays(1))
          .forEach(tx -> opening.merge(tx.getCashaccount().getId(), tx.getCashaccountAmount(), Double::sum));
    }
    List<Cashaccount> copied = new ArrayList<>();
    for (Cashaccount a : accounts) {
      if (included.contains(a.getId())) {
        copied.add(a);
        result.accounts.add(new SimulationPreviewDto.AccountBalance(a.getId(), a.getName(), a.getCurrency(),
            opening.get(a.getId()), added.get(a.getId())));
      }
    }
    addCustodyWarning(result, copied, securityaccounts, dto.getSimulationStartDate());
    return result;
  }

  /**
   * Values the source portfolio on the opening date and turns every position into cash on the account it settles to, or
   * on the account the user assigned to it. Positions without either are reported as unresolved.
   *
   * @param dto              the creation request with the assignments made so far
   * @param mainIdTenant     the tenant whose portfolio is liquidated
   * @param byId             the cash accounts of that tenant by id
   * @param securityaccounts the security accounts of that tenant, for the names of unresolved positions
   * @param opening          receives the opening balance of each cash account
   * @param result           receives the valuation errors and the unresolved positions
   */
  private void previewLiquidation(SimulationTenantCreateDTO dto, Integer mainIdTenant, Map<Integer, Cashaccount> byId,
      List<Securityaccount> securityaccounts, Map<Integer, Double> opening, SimulationPreviewDto result) {
    var snapshot = valuation.value(mainIdTenant, dto.getSimulationStartDate());
    result.errors.addAll(snapshot.errors());
    opening.putAll(snapshot.cashBalances());
    Map<String, Integer> assignments = dto.getLiquidationAssignments() == null ? Map.of()
        : dto.getLiquidationAssignments();
    Set<String> unresolvedKeys = snapshot.positions().stream().filter(p -> p.idCashaccount() == null)
        .map(AlgoHistoricalValuationService.Position::key).collect(Collectors.toSet());
    if (!unresolvedKeys.containsAll(assignments.keySet())
        || assignments.values().stream().anyMatch(id -> !byId.containsKey(id)))
      throw openingInvalid();
    var securityAccounts = securityaccounts.stream()
        .collect(Collectors.toMap(Securityaccount::getId, a -> a.getName()));
    for (var position : snapshot.positions()) {
      Integer destination = position.idCashaccount() != null ? position.idCashaccount()
          : assignments.get(position.key());
      if (destination == null) {
        result.unresolvedPositions.add(new SimulationPreviewDto.UnresolvedPosition(position.key(),
            position.security().getName(), securityAccounts.get(position.idSecurityaccount()),
            position.security().getCurrency(), position.units(), position.closingValue()));
      } else {
        Cashaccount account = byId.get(destination);
        if (account == null)
          throw openingInvalid();
        Double from = snapshot.fx().get(position.security().getCurrency());
        Double to = snapshot.fx().get(account.getCurrency());
        if (from != null && to != null)
          opening.merge(destination, position.closingValue() * from / to, Double::sum);
      }
    }
  }

  /**
   * Returns all simulation tenants for the current user's main tenant, enriched with AlgoTop names.
   */
  public List<SimulationTenantInfo> getSimulationTenants() {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Integer mainIdTenant = user.getActualIdTenant();

    List<Tenant> simTenants = tenantJpaRepository.findByIdParentTenant(mainIdTenant);
    List<SimulationTenantInfo> result = new ArrayList<>();

    for (Tenant sim : simTenants) {
      String algoTopName = null;
      String replayBlockedReason = null;
      if (sim.getIdAlgoTop() != null) {
        AlgoTop algoTop = algoTopJpaRepository.findById(sim.getIdAlgoTop()).orElse(null);
        if (algoTop != null) {
          algoTopName = algoTop.getName();
          var readiness = readinessService.attach(algoTop,
              grafioschtrader.service.AlgoTopReadinessService.currentLocale());
          replayBlockedReason = readiness.readyForReplay() ? null : readiness.issues().getFirst().message();
        }
      }

      // Check if simulation has transactions
      long txCount = transactions.countByIdTenant(sim.getIdTenant());

      SimulationTenantInfo info = new SimulationTenantInfo(sim.getIdTenant(), sim.getTenantName(), sim.getIdAlgoTop(),
          algoTopName, txCount > 0);
      info.setActive(runActivity.isActive(sim.getIdTenant()));
      info.setReplayBlockedReason(replayBlockedReason);
      info.setSimulationStartDate(sim.getSimulationStartDate());
      info.setInitializationMode(sim.getSimulationInitializationMode());
      info.setReplayed(simulationResults.findByIdTenant(sim.getIdTenant()).isPresent());
      result.add(info);
    }
    return result;
  }

  /**
   * Reports what limits the opening date of an environment of this hierarchy, so the dialog can say it up front. The
   * universe date is the latest of the first quotes of the instruments the replay can trade or read a signal from, and
   * of their currency pairs, because a replay can only decide once every one of them has data. Nothing here is
   * enforced: an earlier opening date stays allowed and is merely uninformative until the data begins.
   *
   * @param idAlgoTop   the hierarchy the environment would belong to
   * @param openingDate the date currently entered in the dialog, or null before one is chosen. It only adds what the
   *                    portfolio cannot value on that day and never rejects the date.
   * @return the dates, with the universe date left empty when an instrument has no price data at all
   */
  @Transactional(readOnly = true)
  public SimulationDateBounds getSimulationDateBounds(Integer idAlgoTop, LocalDate openingDate) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Integer mainIdTenant = user.getActualIdTenant();
    AlgoTop algoTop = algoTopJpaRepository.findById(idAlgoTop).orElse(null);
    if (algoTop == null || !mainIdTenant.equals(algoTop.getIdTenant()))
      throw new DataViolationException("id.algo.top", "simulation.algotop.not.found", null);
    SimulationDateBounds bounds = new SimulationDateBounds();
    bounds.firstTransactionDate = source.firstTransactionDate(mainIdTenant);
    if (openingDate != null && openingDate.isBefore(LocalDate.now()))
      bounds.unpricedAtOpeningDate.addAll(valuation.value(mainIdTenant, openingDate).errors());
    Collection<Security> securities = strategyUniverse(algoTop);
    if (securities.isEmpty())
      return bounds;
    Tenant tenant = tenantJpaRepository.findById(mainIdTenant).orElseThrow();
    Map<Integer, String> universe = new LinkedHashMap<>();
    securities.forEach(s -> universe.put(s.getIdSecuritycurrency(), s.getName()));
    for (String currency : securities.stream().map(Security::getCurrency)
        .collect(Collectors.toCollection(TreeSet::new))) {
      if (currency.equals(tenant.getCurrency()))
        continue;
      Currencypair pair = currencypairJpaRepository.findByFromCurrencyAndToCurrency(currency, tenant.getCurrency());
      if (pair == null)
        pair = currencypairJpaRepository.findByFromCurrencyAndToCurrency(tenant.getCurrency(), currency);
      // A pair that does not exist yet is not a price problem of an instrument; the valuation reports it when it is
      // actually needed, and naming it here would only puzzle the user before anything was chosen.
      if (pair != null)
        universe.put(pair.getIdSecuritycurrency(), currency + "/" + tenant.getCurrency());
    }
    Map<Integer, LocalDate> firstQuote = historyquoteJpaRepository
        .getMinMaxDateByIdSecuritycurrencyIds(List.copyOf(universe.keySet())).stream()
        .filter(m -> m.getMinDate() != null)
        .collect(Collectors.toMap(IMinMaxDateHistoryquote::getIdSecuritycurrency, IMinMaxDateHistoryquote::getMinDate));
    LocalDate latestStart = null;
    for (var member : universe.entrySet()) {
      LocalDate start = firstQuote.get(member.getKey());
      if (start == null) {
        bounds.instrumentsWithoutHistory.add(member.getValue());
      } else if (latestStart == null || start.isAfter(latestStart)) {
        latestStart = start;
      }
    }
    bounds.universeFromDate = bounds.instrumentsWithoutHistory.isEmpty() ? latestStart : null;
    return bounds;
  }

  /**
   * Collects the instruments a replay of this hierarchy depends on: every security of the tree, the members of an
   * active mean reversion scope - the only path through which the linked watchlist enters a replay - and the reference
   * security of an active exposure signal. The watchlist itself is not taken whole, because a strategy that does not
   * work on it would otherwise inherit the shortest price history of an unrelated list.
   *
   * @param algoTop the hierarchy
   * @return the instruments, each once, in the order they were found
   */
  private Collection<Security> strategyUniverse(AlgoTop algoTop) {
    Integer idTenant = algoTop.getIdTenant();
    Map<Integer, Security> universe = new LinkedHashMap<>();
    for (AlgoAssetclass bucket : algoAssetclassJpaRepository.findByIdTenantAndIdAlgoAssetclassParent(idTenant,
        algoTop.getId())) {
      algoSecurityJpaRepository.findByIdAlgoSecurityParentAndIdTenant(bucket.getId(), idTenant).stream()
          .map(AlgoSecurity::getSecurity).filter(Objects::nonNull)
          .forEach(s -> universe.putIfAbsent(s.getIdSecuritycurrency(), s));
    }
    alertScopeResolver.resolveForAlgoTop(algoTop).stream()
        .filter(s -> s.active() && AlgoMeanReversionEvaluationService.isMeanReversion(s.strategy()))
        .forEach(s -> universe.putIfAbsent(s.security().getIdSecuritycurrency(), s.security()));
    for (var scope : exposureScopeResolver.resolve(algoTop, null)) {
      ExposureSignalConfig config;
      try {
        config = AlertConfigAdapter.read(scope.strategy(), ExposureSignalConfig.class);
      } catch (RuntimeException e) {
        // An unreadable configuration is the readiness check's finding; it does not change what the data allows.
        continue;
      }
      if (config != null && config.getSignalBinding() == ExposureSignalBinding.SIGNAL_REFERENCE
          && config.getIdReferenceSecurity() != null && !universe.containsKey(config.getIdReferenceSecurity())) {
        Security reference = securityJpaRepository.findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency(
            config.getIdReferenceSecurity(), idTenant);
        if (reference != null)
          universe.put(reference.getIdSecuritycurrency(), reference);
      }
    }
    return universe.values();
  }

  /**
   * Deletes a simulation tenant and all its data. Validates that the caller owns the simulation tenant.
   *
   * @param idSimTenant the ID of the simulation tenant to delete
   */
  public void deleteSimulationTenant(Integer idSimTenant) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Integer mainIdTenant = user.getActualIdTenant();

    // Home before environment, the same order creation and replay preparation use, so that the three can never wait
    // on each other in a cycle. Holding home also stops a replay being submitted between the check and the delete.
    em.find(Tenant.class, mainIdTenant, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
    requireOwnedEnvironment(idSimTenant, mainIdTenant);
    // Deleting an environment under its own worker would pull the accounts out from beneath the transactions it is
    // still booking. The user cancels and waits; a delete never cancels on their behalf, because the fills already
    // booked are theirs to look at first.
    if (runActivity.isActive(idSimTenant)) {
      throw new DataViolationException("id.tenant", "gt.simulation.delete.run.active", null);
    }
    em.find(Tenant.class, idSimTenant, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);

    cleanup.deleteTenantData(idSimTenant);
    em.clear();
    tenantJpaRepository.deleteById(idSimTenant);
  }

  /**
   * Returns the environment when it is a simulation environment of the given main tenant.
   *
   * @param idSimTenant  the environment
   * @param mainIdTenant the main tenant of the caller
   * @return the environment
   */
  private Tenant requireOwnedEnvironment(Integer idSimTenant, Integer mainIdTenant) {
    Tenant simTenant = tenantJpaRepository.findById(idSimTenant).orElse(null);
    if (simTenant == null || simTenant.getTenantKindType() != TenantKindType.SIMULATION_COPY
        || !mainIdTenant.equals(simTenant.getIdParentTenant()))
      throw new DataViolationException("id.tenant", "simulation.algotop.not.found", null);
    return simTenant;
  }

  /**
   * Reconstructs the definition an environment was created with, so the dialog can be opened on it for a change. With
   * manual cash the balances are read back from the opening deposits and keyed by the source cash account of the main
   * tenant. The copied accounts keep no reference to their source, so an account is matched by portfolio name, account
   * name and currency; one that was renamed since is left out and has to be entered again. Liquidation assignments are
   * not reconstructed, the preview asks for any position that still needs one.
   *
   * @param idSimTenant the environment
   * @return the definition, keyed by the cash accounts of the main tenant
   */
  @Transactional(readOnly = true)
  public SimulationTenantCreateDTO getSimulationDefinition(Integer idSimTenant) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Integer mainIdTenant = user.getActualIdTenant();
    Tenant simTenant = requireOwnedEnvironment(idSimTenant, mainIdTenant);
    SimulationTenantCreateDTO dto = new SimulationTenantCreateDTO();
    dto.setIdAlgoTop(simTenant.getIdAlgoTop());
    dto.setTenantName(simTenant.getTenantName());
    dto.setSimulationStartDate(simTenant.getSimulationStartDate());
    dto.setInitializationMode(simTenant.getSimulationInitializationMode());
    if (simTenant.getSimulationInitializationMode() == SimulationInitializationMode.MANUAL_CASH
        && simTenant.getSimulationStartDate() != null)
      dto.setCashBalances(openingBalancesBySource(idSimTenant, mainIdTenant, simTenant.getSimulationStartDate()));
    return dto;
  }

  /**
   * Sums the opening deposits of each cash account of an environment and keys them by the matching cash account of the
   * main tenant. An account without a deposit was copied with a zero balance and is returned with 0.
   */
  private Map<Integer, Double> openingBalancesBySource(Integer idSimTenant, Integer mainIdTenant, LocalDate opening) {
    Map<Integer, Double> deposited = new HashMap<>();
    source.transactions(idSimTenant, opening.plusDays(1)).stream()
        .filter(tx -> tx.getTransactionType() == TransactionType.DEPOSIT)
        .forEach(tx -> deposited.merge(tx.getCashaccount().getId(), tx.getCashaccountAmount(), Double::sum));
    Map<String, List<Cashaccount>> sourceByKey = source.cashaccounts(mainIdTenant).stream()
        .collect(Collectors.groupingBy(SimulationTenantService::accountKey));
    Map<Integer, Double> balances = new LinkedHashMap<>();
    for (Cashaccount copied : source.cashaccounts(idSimTenant)) {
      List<Cashaccount> matches = sourceByKey.getOrDefault(accountKey(copied), List.of());
      if (matches.size() == 1)
        balances.put(matches.getFirst().getId(), deposited.getOrDefault(copied.getId(), 0.0));
    }
    return balances;
  }

  private static String accountKey(Cashaccount account) {
    return account.getPortfolio().getName() + "\u0000" + account.getName() + "\u0000" + account.getCurrency();
  }

  /**
   * Copies the watchlist referenced by the AlgoTop strategy to the simulation tenant. The copied watchlist contains the
   * same securities as the original but belongs to the simulation tenant.
   *
   * @param sourceWatchlist the validated strategy watchlist, or null when none is copied
   * @param securities      the membership checked against the copy limits
   * @param simIdTenant     the ID of the simulation tenant
   */
  private void copyWatchlistForAlgoTop(Watchlist sourceWatchlist, List<Securitycurrency<?>> securities,
      Integer simIdTenant) {
    if (sourceWatchlist == null) {
      return;
    }
    // Copy membership while retaining the globally shared securities.
    Watchlist simWatchlist = new Watchlist(simIdTenant, sourceWatchlist.getName());
    simWatchlist.setSecuritycurrencyList(securities);
    em.persist(simWatchlist);
    em.flush();
  }

  private Map<Integer, Portfolio> copyPortfolios(List<Portfolio> portfolios, Integer targetIdTenant) {
    Map<Integer, Portfolio> portfolioMap = new HashMap<>();
    for (Portfolio original : portfolios) {
      Integer oldId = original.getId();
      Portfolio portfolio = new Portfolio();
      BeanUtils.copyProperties(original, portfolio);
      portfolio.setClosedUntil(null);
      portfolio.setIdTenant(targetIdTenant);
      portfolio.setIdPortfolio(null);
      portfolio.setSecuritycashaccountList(new ArrayList<>());
      em.persist(portfolio);
      portfolioMap.put(oldId, portfolio);
    }
    em.flush();
    return portfolioMap;
  }

  private Map<Integer, Securityaccount> copySecurityAccounts(List<Securityaccount> securityaccounts,
      Integer targetIdTenant, Map<Integer, Portfolio> portfolioMap) {
    Map<Integer, Securityaccount> securityAccountMap = new HashMap<>();
    for (Securityaccount original : securityaccounts) {
      Integer oldId = original.getId();
      Securityaccount sa = new Securityaccount();
      BeanUtils.copyProperties(original, sa);
      sa.setIdTenant(targetIdTenant);
      sa.setIdSecuritycashAccount(null);
      sa.setIdOriginSecurityaccount(oldId);
      sa.setSecurityTransactionList(null);
      sa.setPortfolio(portfolioMap.get(sa.getPortfolio().getIdPortfolio()));
      List<SecaccountTradingPeriod> freshPeriods = new ArrayList<>();
      for (SecaccountTradingPeriod originalPeriod : original.getTradingPeriods()) {
        SecaccountTradingPeriod tp = new SecaccountTradingPeriod();
        BeanUtils.copyProperties(originalPeriod, tp);
        tp.setIdSecaccountTradingPeriod(null);
        tp.setIdSecuritycashAccount(null);
        freshPeriods.add(tp);
      }
      sa.replaceTradingPeriods(freshPeriods);
      grafioschtrader.service.YamlConfigurationValidation.requireValid(
          grafioschtrader.service.YamlConfigurationValidation.Format.FEES_ACCOUNT, sa.getFeeModelYaml(),
          "fee.model.yaml");
      em.persist(sa);
      securityAccountMap.put(oldId, sa);
    }
    em.flush();
    return securityAccountMap;
  }

  private Map<Integer, Cashaccount> copyCashAccounts(List<Cashaccount> cashaccounts, Integer targetIdTenant,
      Map<Integer, Portfolio> portfolioMap, Map<Integer, Securityaccount> securityAccountMap) {
    Map<Integer, Cashaccount> cashAccountMap = new HashMap<>();
    for (Cashaccount original : cashaccounts) {
      Integer oldId = original.getId();
      Cashaccount ca = new Cashaccount();
      BeanUtils.copyProperties(original, ca);
      ca.setIdTenant(targetIdTenant);
      ca.setTransactionList(null);
      if (ca.getConnectIdSecurityaccount() != null) {
        Securityaccount mapped = securityAccountMap.get(ca.getConnectIdSecurityaccount());
        ca.setConnectIdSecurityaccount(mapped != null ? mapped.getIdSecuritycashAccount() : null);
      }
      ca.setIdSecuritycashAccount(null);
      ca.setPortfolio(portfolioMap.get(ca.getPortfolio().getIdPortfolio()));
      em.persist(ca);
      cashAccountMap.put(oldId, ca);
    }
    em.flush();
    return cashAccountMap;
  }

  /**
   * Copies transactions from the source tenant to the simulation tenant up to the given reference date (inclusive). All
   * tenant-specific references are remapped to the simulation tenant's entities to ensure no references to the source
   * tenant remain:
   * <ul>
   * <li>{@code idTransaction} — reset to null, JPA auto-generates a new primary key</li>
   * <li>{@code idTenant} — set to {@code targetIdTenant}</li>
   * <li>{@code cashaccount} — remapped via {@code cashAccountMap} (source cash account ID → simulation
   * Cashaccount)</li>
   * <li>{@code idSecurityaccount} — remapped via {@code securityAccountMap} (source security account ID → simulation
   * Securityaccount)</li>
   * <li>{@code connectedIdTransaction} — remapped using a two-pass algorithm: the first pass resolves backward
   * references (connected transaction already copied), while forward references (connected transaction not yet copied)
   * are deferred and resolved in the second pass. This handles mutual references in account transfers and
   * one-directional references in margin instruments (close/finance cost → open position).</li>
   * <li>{@code idSecurityActionApp} — kept only for the legs of a spin-off, which keep their role as well: the source
   * application is copied into the simulation tenant once and the legs refer to that copy, so the opening cost basis
   * splits the parent's cost as in the source tenant. Every other system booking loses the link and becomes an ordinary
   * transaction. All legs of an application share one timestamp and are therefore copied together.</li>
   * </ul>
   * Fields referencing shared (non-tenant-specific) entities are left unchanged: {@code security} (global),
   * {@code idCurrencypair} (global).
   *
   * @param originals          opening transactions selected up to the inclusive cutoff and checked against the limit
   * @param targetIdTenant     the simulation tenant ID to copy transactions into
   * @param securityAccountMap mapping from source security account IDs to simulation Securityaccount entities
   * @param cashAccountMap     mapping from source cash account IDs to simulation Cashaccount entities
   */
  private void copyTransactionsUpToDate(List<Transaction> originals, Integer targetIdTenant,
      Map<Integer, Securityaccount> securityAccountMap, Map<Integer, Cashaccount> cashAccountMap) {
    Map<Integer, Transaction> copied = new HashMap<>();
    // Source application id -> its copy in the simulation tenant, null when the source application is gone
    Map<Integer, SecurityActionApplication> spinOffApplications = new HashMap<>();
    // Copied in the order of the calculation, so that the new ids keep it for transactions of the same minute
    for (Transaction original : SecurityCalcService.sortForCalculation(originals)) {
      Transaction tx = new Transaction();
      BeanUtils.copyProperties(original, tx);
      // The security getter and setter have different JavaBean property names.
      tx.setSecuritycurrency(original.getSecurity());
      tx.setIdTransaction(null);
      tx.setTransactionTime(original.getTransactionDate().atTime(original.getTransactionTime().toLocalTime()));
      tx.setIdTenant(targetIdTenant);
      tx.setSimulationOpening(true);
      tx.setAlgoFillId(null);
      tx.setAlgoSignalId(null);
      tx.setIdStandingOrder(null);
      SecurityActionApplication spinOffCopy = original.getSecurityActionRole() == null ? null
          : spinOffApplications.computeIfAbsent(original.getIdSecurityActionApp(),
              id -> copySpinOffApplication(id, targetIdTenant));
      if (spinOffCopy != null) {
        tx.setIdSecurityActionApp(spinOffCopy.getIdSecurityActionApp());
      } else {
        tx.setIdSecurityActionApp(null);
        dropSpinOffRole(original, tx);
      }
      tx.setIdSecurityTransfer(null);
      tx.setCashaccount(cashAccountMap.get(original.getCashaccount().getId()));
      tx.setConnectedIdTransaction(null);
      if (original.getIdSecurityaccount() != null) {
        Securityaccount account = securityAccountMap.get(original.getIdSecurityaccount());
        if (account == null)
          throw AlgoHistoricalValuationService.invalid(AlgoHistoricalValuationService.FIELD_SIMULATION_START_DATE,
              "simulation.opening.unresolved", original.getId());
        tx.setIdSecurityaccount(account.getId());
      }
      em.persist(tx);
      copied.put(original.getId(), tx);
    }
    em.flush();
    for (Transaction original : originals) {
      if (original.getConnectedIdTransaction() == null)
        continue;
      Transaction linked = copied.get(original.getConnectedIdTransaction());
      if (linked == null && original.getSecurity() != null && original.getSecurity().isMarginInstrument())
        throw AlgoHistoricalValuationService.invalid(AlgoHistoricalValuationService.FIELD_SIMULATION_START_DATE,
            "simulation.opening.unresolved", original.getId());
      copied.get(original.getId()).setConnectedIdTransaction(linked == null ? null : linked.getId());
    }
    em.flush();
  }

  /**
   * Copies the source tenant's application of a spin-off into the simulation tenant, so that the copied legs keep their
   * role and the cost basis of the opening state splits the parent's cost exactly as in the source tenant. The copy
   * refers to the same shared action and calculates with its allotments. It is no application of a user and therefore
   * leaves the applied count of the action alone.
   *
   * @param idSecurityActionApp the application of the source tenant the legs refer to
   * @param targetIdTenant      the simulation tenant
   * @return the persisted copy, or null when the source application no longer exists
   */
  private SecurityActionApplication copySpinOffApplication(Integer idSecurityActionApp, Integer targetIdTenant) {
    SecurityActionApplication original = idSecurityActionApp == null ? null
        : securityActionApplicationJpaRepository.findById(idSecurityActionApp).orElse(null);
    if (original == null) {
      return null;
    }
    SecurityActionApplication copy = new SecurityActionApplication();
    copy.setSecurityAction(original.getSecurityAction());
    copy.setIdTenant(targetIdTenant);
    copy.setAppliedTime(original.getAppliedTime());
    copy.setReversed(false);
    em.persist(copy);
    em.flush();
    return copy;
  }

  /**
   * A leg whose source application is gone becomes an ordinary sale or purchase. Without its role the child purchase is
   * validated like any purchase, which counts the rounding difference with the opposite sign.
   */
  private static void dropSpinOffRole(Transaction original, Transaction copy) {
    copy.setSecurityActionRole(null);
    if (original.getSecurityActionRole() == SecurityActionRole.SPIN_OFF_CHILD
        && copy.getCashaccountRoundingDiff() != null) {
      copy.setCashaccountRoundingDiff(-copy.getCashaccountRoundingDiff());
    }
  }

  private void createDepositTransactions(Integer simIdTenant, Map<Integer, Cashaccount> cashAccountMap,
      Map<Integer, Double> cashBalances, LocalDate openingDate) throws Exception {
    LocalDateTime now = openingDate.atStartOfDay();

    for (Map.Entry<Integer, Double> entry : cashBalances.entrySet()) {
      Integer originalCashAccountId = entry.getKey();
      Double amount = entry.getValue();
      if (amount == null || amount == 0.0) {
        continue;
      }

      Cashaccount simCashAccount = cashAccountMap.get(originalCashAccountId);
      if (simCashAccount == null) {
        continue;
      }

      // Opening cash may be negative even where normal trading disallows a new overdraft.
      Double borrowingRate = simCashAccount.getBorrowingRate();
      LocalDate activeToDate = simCashAccount.getActiveToDate();
      simCashAccount.setBorrowingRate(0.0);
      simCashAccount.setActiveToDate(null);
      Transaction deposit = new Transaction(simCashAccount, amount,
          amount > 0 ? TransactionType.DEPOSIT : TransactionType.WITHDRAWAL, now);
      deposit.setIdTenant(simIdTenant);
      deposit.setSimulationOpening(true);
      deposit.setSkipClosedUntilCheck(true);
      transactions.saveOnlyAttributes(deposit, null, Set.of());
      simCashAccount.setBorrowingRate(borrowingRate);
      simCashAccount.setActiveToDate(activeToDate);
    }
    em.flush();
  }
}
