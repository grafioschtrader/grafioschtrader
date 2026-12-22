package grafioschtrader.repository;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.TaskDataChange;
import grafiosch.entities.TenantBase;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.repository.TenantBaseImpl;
import grafiosch.repository.UserJpaRepository;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.entities.Tenant;
import grafioschtrader.sector.EquityIssueService;
import grafioschtrader.service.AlgoHistoricalValuationService;
import grafioschtrader.service.SimulationRunActivityService;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TenantKindType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;

public class TenantJpaRepositoryImpl extends TenantBaseImpl<Tenant> implements TenantJpaRepositoryCustom {

  @PersistenceContext
  private EntityManager em;

  @Autowired
  private TenantJpaRepository tenantJpaRepository;

  @Autowired
  private UserJpaRepository userJpaRepository;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private SimulationCleanupRepository simulationCleanupRepository;

  @Autowired
  private SimulationRunActivityService simulationRunActivityService;

  @Autowired
  @Lazy
  private EquityIssueService equityIssueService;

  /**
   * The restored Flyway history already includes the sector migration. Reuse its seed statements so that a new
   * installation can parse holdings without copying the previous installation's mappings, market classes or user
   * limits. The MIC lookup needs the stockexchange_mic rows from the data script, so it must run after the export
   * inserts.
   */
  @Override
  protected String restoreDefaults() throws IOException {
    var migration = new ClassPathResource("db/migration/V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql");
    return Pattern.compile("(?ms)^INSERT IGNORE INTO (?:provider_value_map|country_market_class|entity_limit)\\b.*?;$")
        .matcher(migration.getContentAsString(StandardCharsets.UTF_8)).results().map(MatchResult::group)
        .collect(Collectors.joining("\n", "\n", "\n"));
  }

  @Override
  protected void afterDeleteTenantData() {
    equityIssueService.deleteUnreferenced();
  }

  /** Deletes child environments while holding the same home-before-environment locks as creation and replay. */
  @Override
  protected void beforeDeleteTenantData(Integer idTenant) {
    em.find(Tenant.class, idTenant, LockModeType.PESSIMISTIC_WRITE);
    List<Integer> environments = tenantJpaRepository.findByIdParentTenant(idTenant).stream().map(Tenant::getId).sorted()
        .toList();
    // Check the whole family before cleanup; a queued or cancelling worker still owns its environment.
    for (Integer environment : environments) {
      if (simulationRunActivityService.isActive(environment)) {
        throw new DataViolationException("id.tenant", "gt.simulation.delete.run.active", null);
      }
      em.find(Tenant.class, environment, LockModeType.PESSIMISTIC_WRITE);
    }
    for (Integer environment : environments) {
      simulationCleanupRepository.deleteTenantData(environment);
      em.clear();
      tenantJpaRepository.deleteById(environment);
      // Complete the JPA deletion before clearing the persistence context for the next environment.
      em.flush();
    }
  }

  @Override
  @Transactional
  @Modifying
  public Tenant removeAllWatchlistByIdTenant(final Integer idTenant) {
    em.createQuery("DELETE FROM Watchlist w WHERE idTenant = ?1").setParameter(1, idTenant).executeUpdate();
    return tenantJpaRepository.getReferenceById(idTenant);
  }

  @Override
  @Transactional
  @Modifying
  public Tenant removeAllPortfolios(final Integer idTenant) {
    em.createQuery("DELETE FROM Portfolio p WHERE idTenant = ?1").setParameter(1, idTenant).executeUpdate();
    return tenantJpaRepository.getReferenceById(idTenant);
  }

  @Override
  @Transactional
  @Modifying
  public Tenant attachWatchlist(final Integer idTenant) {
    Tenant tenantFull = tenantJpaRepository.getReferenceById(idTenant);
    tenantFull = em.merge(tenantFull);
    tenantFull.getWatchlistList().size();
    return tenantFull;
  }

  @Override
  @Transactional
  @Modifying
  public Tenant saveOnlyAttributes(final Tenant tenant, Tenant existingEntity,
      final Set<Class<? extends Annotation>> updatePropertyLevelClasses) {
    Tenant createEditTenant = tenant;
    boolean currencyChanged = existingEntity == null
        || !Objects.equals(existingEntity.getCurrency(), tenant.getCurrency());
    User user = null;
    if (tenant.getIdTenant() != null) {
      createEditTenant = tenantJpaRepository.getReferenceById(tenant.getIdTenant());
      if (!Objects.equals(createEditTenant.getSimulationStartDate(), tenant.getSimulationStartDate()) || !Objects
          .equals(createEditTenant.getSimulationInitializationMode(), tenant.getSimulationInitializationMode()))
        throw AlgoHistoricalValuationService.invalid("simulation.date.immutable", "");
      Integer monitoringTop = createEditTenant.getIdAlgoTop();
      createEditTenant.updateThis(tenant);
      // Assignment is writable only through the monitoring operation (also protects simulation links).
      createEditTenant.setIdAlgoTop(monitoringTop);
    } else {
      // Attach tenant to existing user
      user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
      createEditTenant.setCreateIdUser(user.getIdUser());
      createEditTenant.setTenantKindType(TenantKindType.MAIN);
      createEditTenant.setSimulationStartDate(null);
      createEditTenant.setSimulationInitializationMode(null);
      createEditTenant.setIdParentTenant(null);
      createEditTenant.setIdAlgoTop(null);
    }
    final Tenant teantNew = tenantJpaRepository.save(createEditTenant);

    if (user != null && user.getIdTenant() == null) {
      user.setIdTenant(teantNew.getIdTenant());
      userJpaRepository.save(user);
    }
    if (currencyChanged) {
      // Holding tables recreation
      taskDataChangeJpaRepository.save(new TaskDataChange(TaskTypeExtended.CURRENCY_CHANGED_ON_TENANT_OR_PORTFOLIO,
          TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), teantNew.getIdTenant(), Tenant.class.getSimpleName()));
    }
    return teantNew;
  }

  @Override
  public boolean isExcludeDividendTaxcost() {
    final Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    final Tenant tenant = tenantJpaRepository.getReferenceById(((User) authentication.getDetails()).getIdTenant());
    return (tenant.isExcludeDivTax());
  }

  @Override
  @Transactional
  public Optional<Tenant> createNotExistingCurrencypairs(Integer idTenant) {
    Optional<Tenant> tenantOpt = tenantJpaRepository.findById(idTenant);
    if (tenantOpt.isPresent()) {
      Tenant tenant = tenantOpt.get();
      Set<String> existingFromCurrency = currencypairJpaRepository.getFromCurrencyByToCurrency(tenant.getCurrency());
      Set<String> requiredFromCurrency = new HashSet<>();
      tenant.getPortfolioList().forEach(p -> requiredFromCurrency.add(p.getCurrency()));
      requiredFromCurrency.addAll(
          currencypairJpaRepository.getSecurityTransactionCurrenciesForTenantExclude(idTenant, tenant.getCurrency()));
      // The cash account currencies belong here as well: hold_cashaccount_balance denormalises the pair account
      // currency to tenant currency, and without this the holdings rebuild would create it itself, without a price
      // history load.
      requiredFromCurrency
          .addAll(currencypairJpaRepository.getCashaccountCurrenciesForTenantExclude(idTenant, tenant.getCurrency()));
      requiredFromCurrency.remove(tenant.getCurrency());
      requiredFromCurrency.removeAll(existingFromCurrency);
      requiredFromCurrency.forEach(fromCurrency -> currencypairJpaRepository.createNonExistingCurrencypair(fromCurrency,
          tenant.getCurrency(), false));
    }
    return tenantOpt;
  }

  @Override
  @Transactional
  public Tenant changeCurrencyTenantAndPortfolios(String currency) {
    Currency.getAvailableCurrencies().contains(Currency.getInstance(currency));
    final Integer idTenant = ((User) SecurityContextHolder.getContext().getAuthentication().getDetails()).getIdTenant();
    final Tenant tenant = tenantJpaRepository.getReferenceById(idTenant);
    tenant.setCurrency(currency);
    tenant.getPortfolioList().forEach(p -> p.setCurrency(currency));
    tenantJpaRepository.save(tenant);
    taskDataChangeJpaRepository.save(new TaskDataChange(TaskTypeExtended.CURRENCY_CHANGED_ON_TENANT_AND_PORTFOLIO,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), tenant.getIdTenant(), TenantBase.TABNAME));
    return tenant;
  }

  @Override
  public Tenant setWatchlistForPerformance(Integer idWatchlist) {
    final Integer idTenant = ((User) SecurityContextHolder.getContext().getAuthentication().getDetails()).getIdTenant();
    final Tenant tenant = tenantJpaRepository.getReferenceById(idTenant);
    tenant.setIdWatchlistPerformance(idWatchlist);
    tenantJpaRepository.save(tenant);
    return tenant;
  }

}
