package grafioschtrader.repository;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.BaseConstants;
import grafiosch.common.UDFSharedValueHelper;
import grafiosch.entities.UDFData;
import grafiosch.entities.UDFData.UDFDataKey;
import grafiosch.entities.UDFDataShared;
import grafiosch.entities.UDFMetadata;
import grafiosch.entities.UDFMetadataGeneral;
import grafiosch.entities.User;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.CorrelationSet;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.SecaccountTradingPeriod;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.SecurityTransfer;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.StandingOrder;
import grafioschtrader.entities.StandingOrderCashaccount;
import grafioschtrader.entities.StandingOrderSecurity;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.Transaction;
import grafioschtrader.entities.UDFDataFill;
import grafioschtrader.entities.UDFDataFill.UDFDataFillKey;
import grafioschtrader.entities.UDFMetadataSecurity;
import grafioschtrader.entities.Watchlist;
import grafioschtrader.entities.WatchlistIndicatorColumn;
import grafioschtrader.service.PerformanceBenchmarkService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;

/**
 * Writes the demo copy of a source tenant into an empty target tenant. Its caller is {@link DemoAccountResetService},
 * which empties the demo tenant in the same transaction before, so this class never deletes anything.
 *
 * <p>
 * Entities are copied one by one from the source, remapping all tenant-specific foreign keys to the newly persisted
 * target entities. Global references (securities, currency pairs) are shared and left unchanged. Left out are
 * algorithmic data, simulation environments, imports, tenant-private instruments, chart shapes, mail, tax year
 * corrections, the AI provider, the daily change counters and the dashboard layout, for which the target falls back to
 * the default layout.
 *
 * <p>
 * Entity copy order follows FK dependencies:
 * <ol>
 * <li>Portfolio (no FK dependencies within tenant)</li>
 * <li>Securityaccount (FK to Portfolio, cascade-persists SecaccountTradingPeriod)</li>
 * <li>Cashaccount (FK to Portfolio, optional FK to Securityaccount)</li>
 * <li>StandingOrder (FK to Cashaccount, StandingOrderSecurity FK to Securityaccount)</li>
 * <li>Watchlist (no tenant-internal FK dependencies)</li>
 * <li>Transaction (FK to Cashaccount, Securityaccount, StandingOrder, self-referential connectedIdTransaction)</li>
 * <li>SecurityTransfer and SecurityActionApplication (FK to the transactions they booked, which point back to
 * them)</li>
 * <li>CorrelationSet (references global securities only)</li>
 * <li>UDF metadata and data (keyed by user ID, not tenant ID)</li>
 * </ol>
 */
@Service
@Transactional
public class CopyTenantService {

  @PersistenceContext
  private EntityManager em;

  @Autowired
  private PerformanceBenchmarkService performanceBenchmarkService;

  @Autowired
  private TenantJpaRepository tenantJpaRepository;

  /**
   * Copies all data from the source user's tenant to the target user's tenant, which must be empty. Each entity type is
   * copied with its tenant-specific FKs remapped via ID maps built during earlier copy steps.
   *
   * @param sourceUser the user whose tenant data is copied from
   * @param targetUser the user whose emptied tenant receives the copy
   */
  public void copyTenant(User sourceUser, User targetUser) {
    Map<Integer, Portfolio> portfolioMap = copyPortfolio(sourceUser.getIdTenant(), targetUser.getIdTenant());
    Map<Integer, Securityaccount> securityaccountMap = copySecurityAccount(sourceUser.getIdTenant(),
        targetUser.getIdTenant(), portfolioMap);
    Map<Integer, Cashaccount> cashaccoutMap = copyCashaccount(sourceUser.getIdTenant(), targetUser.getIdTenant(),
        portfolioMap, securityaccountMap);
    Map<Integer, StandingOrder> standingOrderMap = copyStandingOrder(sourceUser.getIdTenant(), targetUser.getIdTenant(),
        securityaccountMap, cashaccoutMap);
    Map<Integer, Watchlist> watchlistMap = copyWatchlist(sourceUser.getIdTenant(), targetUser.getIdTenant());
    Map<Integer, Transaction> transactionMap = copyTransaction(sourceUser.getIdTenant(), targetUser.getIdTenant(),
        securityaccountMap, cashaccoutMap, standingOrderMap);
    copySecurityTransfer(sourceUser.getIdTenant(), targetUser.getIdTenant(), securityaccountMap, transactionMap);
    copySecurityActionApplication(sourceUser.getIdTenant(), targetUser.getIdTenant(), transactionMap);
    copyWatchlistIndicatorColumn(sourceUser.getIdTenant(), targetUser.getIdTenant(), watchlistMap);
    copyCorrelationSet(sourceUser.getIdTenant(), targetUser.getIdTenant());
    Map<Integer, Integer> fieldMap = copyUDFMetadataGeneral(sourceUser.getIdUser(), targetUser.getIdUser());
    copyUDFMetadataSecurity(fieldMap, sourceUser.getIdUser(), targetUser.getIdUser());
    copyUDFData(fieldMap, sourceUser.getIdUser(), targetUser.getIdUser());
    copyUDFDataFill(fieldMap, sourceUser.getIdUser());
    updateTenantReference(sourceUser.getIdTenant(), targetUser.getIdTenant(), watchlistMap);
  }

  /**
   * Copies all portfolios from the source tenant, resetting PKs and reassigning to the target tenant. The
   * {@code securitycashaccountList} is cleared to avoid cascading stale references — accounts are copied separately.
   * After {@code em.clear()}, loaded entities become detached; nulling the PK lets JPA treat them as new inserts.
   *
   * @param sourceIdTenant the source tenant ID
   * @param targetIdTenant the target tenant ID
   * @return map from source portfolio ID to the newly persisted target Portfolio
   */
  private Map<Integer, Portfolio> copyPortfolio(Integer sourceIdTenant, Integer targetIdTenant) {
    Map<Integer, Portfolio> portfolioMap = new HashMap<>();
    TypedQuery<Portfolio> q = em.createQuery("SELECT p FROM Portfolio p WHERE p.idTenant = ?1", Portfolio.class);
    List<Portfolio> portfolios = q.setParameter(1, sourceIdTenant).getResultList();
    em.clear();
    for (Portfolio portfolio : portfolios) {
      Integer idPortfolio = portfolio.getId();
      portfolio.setIdTenant(targetIdTenant);
      portfolio.setIdPortfolio(null);
      // A private instrument of the source must not become visible to the target through its benchmark
      if (!performanceBenchmarkService.isReadable(portfolio.getIdBenchmark(), targetIdTenant)) {
        portfolio.setIdBenchmark(null);
      }
      portfolio.setSecuritycashaccountList(new ArrayList<>());
      em.persist(portfolio);
      portfolioMap.put(idPortfolio, portfolio);
    }
    em.flush();
    return portfolioMap;
  }

  /**
   * Copies all security accounts from the source tenant. The portfolio FK is remapped via {@code portfolioMap}. The
   * transaction list is cleared to avoid stale cascade references.
   *
   * <p>
   * Trading periods require special handling: after {@code em.clear()}, the {@code tradingPeriods} field holds a
   * Hibernate PersistentBag from the old persistence context. The regular setter preserves this reference (for
   * orphanRemoval tracking), which causes "Don't change the reference to a collection with delete-orphan enabled" on
   * {@code em.persist()}. {@code replaceTradingPeriods()} replaces the PersistentBag with a plain ArrayList. Each
   * period's PK is nulled to let JPA auto-generate new IDs.
   *
   * @param sourceIdTenant the source tenant ID
   * @param targetIdTenant the target tenant ID
   * @param portfolioMap   mapping from source portfolio IDs to target Portfolio entities
   * @return map from source security account ID to the newly persisted target Securityaccount
   */
  private Map<Integer, Securityaccount> copySecurityAccount(Integer sourceIdTenant, Integer targetIdTenant,
      Map<Integer, Portfolio> portfolioMap) {
    Map<Integer, Securityaccount> securityAccountMap = new HashMap<>();
    TypedQuery<Securityaccount> q = em.createQuery("SELECT c FROM Securityaccount c WHERE c.idTenant = ?1",
        Securityaccount.class);
    List<Securityaccount> securityaccounts = q.setParameter(1, sourceIdTenant).getResultList();
    em.clear();
    for (Securityaccount securityaccount : securityaccounts) {
      Integer idSecurityaccount = securityaccount.getId();
      securityaccount.setIdTenant(targetIdTenant);
      securityaccount.setIdSecuritycashAccount(null);
      securityaccount.setSecurityTransactionList(null);
      securityaccount.setPortfolio(portfolioMap.get(securityaccount.getPortfolio().getIdPortfolio()));
      List<SecaccountTradingPeriod> freshPeriods = new ArrayList<>();
      for (SecaccountTradingPeriod tp : securityaccount.getTradingPeriods()) {
        tp.setIdSecaccountTradingPeriod(null);
        freshPeriods.add(tp);
      }
      securityaccount.replaceTradingPeriods(freshPeriods);
      grafioschtrader.service.YamlConfigurationValidation.requireValid(
          grafioschtrader.service.YamlConfigurationValidation.Format.FEES_ACCOUNT, securityaccount.getFeeModelYaml(),
          "fee.model.yaml");
      em.persist(securityaccount);
      securityAccountMap.put(idSecurityaccount, securityaccount);
    }
    em.flush();
    return securityAccountMap;
  }

  /**
   * Copies all cash accounts from the source tenant. The portfolio FK is remapped via {@code portfolioMap}. The
   * optional {@code connectIdSecurityaccount} (margin account link) is remapped via {@code securityaccountMap}. The
   * transaction list is cleared to prevent stale cascade references.
   *
   * @param sourceIdTenant     the source tenant ID
   * @param targetIdTenant     the target tenant ID
   * @param portfolioMap       mapping from source portfolio IDs to target Portfolio entities
   * @param securityaccountMap mapping from source security account IDs to target Securityaccount entities
   * @return map from source cash account ID to the newly persisted target Cashaccount
   */
  private Map<Integer, Cashaccount> copyCashaccount(Integer sourceIdTenant, Integer targetIdTenant,
      Map<Integer, Portfolio> portfolioMap, Map<Integer, Securityaccount> securityaccountMap) {
    Map<Integer, Cashaccount> cashaccountMap = new HashMap<>();
    TypedQuery<Cashaccount> q = em.createQuery("SELECT c FROM Cashaccount c WHERE c.idTenant = ?1", Cashaccount.class);
    List<Cashaccount> cashaccounts = q.setParameter(1, sourceIdTenant).getResultList();
    em.clear();
    for (Cashaccount cashaccount : cashaccounts) {
      Integer idCashaccount = cashaccount.getId();
      cashaccount.setIdTenant(targetIdTenant);
      cashaccount.setTransactionList(null);
      if (cashaccount.getConnectIdSecurityaccount() != null) {
        cashaccount.setConnectIdSecurityaccount(
            securityaccountMap.get(cashaccount.getConnectIdSecurityaccount()).getIdSecuritycashAccount());
      }
      cashaccount.setIdSecuritycashAccount(null);
      cashaccount.setPortfolio(portfolioMap.get(cashaccount.getPortfolio().getIdPortfolio()));
      em.persist(cashaccount);
      cashaccountMap.put(idCashaccount, cashaccount);
    }
    em.flush();
    return cashaccountMap;
  }

  /**
   * Copies all standing orders from the source tenant. Uses a polymorphic JPA query that returns both
   * {@link StandingOrderCashaccount} and {@link StandingOrderSecurity} subtypes via JOINED inheritance. The cash
   * account FK is remapped for all standing orders. For {@code StandingOrderSecurity}, the {@code idSecurityaccount} is
   * additionally remapped. Global references ({@code security}, {@code idCurrencypair}) are left unchanged.
   *
   * <p>
   * Child tables ({@code standing_order_cashaccount}, {@code standing_order_security}) are auto-persisted by JPA JOINED
   * inheritance. {@code StandingOrderFailure} rows (runtime failure history) are intentionally not copied.
   *
   * @param sourceIdTenant     the source tenant ID
   * @param targetIdTenant     the target tenant ID
   * @param securityaccountMap mapping from source security account IDs to target Securityaccount entities
   * @param cashaccountMap     mapping from source cash account IDs to target Cashaccount entities
   * @return map from source standing order ID to the newly persisted target StandingOrder
   */
  private Map<Integer, StandingOrder> copyStandingOrder(Integer sourceIdTenant, Integer targetIdTenant,
      Map<Integer, Securityaccount> securityaccountMap, Map<Integer, Cashaccount> cashaccountMap) {
    Map<Integer, StandingOrder> standingOrderMap = new HashMap<>();
    TypedQuery<StandingOrder> q = em.createQuery("SELECT s FROM StandingOrder s WHERE s.idTenant = ?1",
        StandingOrder.class);
    List<StandingOrder> standingOrders = q.setParameter(1, sourceIdTenant).getResultList();
    em.clear();
    for (StandingOrder so : standingOrders) {
      Integer oldId = so.getIdStandingOrder();
      so.setIdStandingOrder(null);
      so.setIdTenant(targetIdTenant);
      so.setCashaccount(cashaccountMap.get(so.getCashaccount().getIdSecuritycashAccount()));
      if (so instanceof StandingOrderSecurity sos) {
        sos.setIdSecurityaccount(securityaccountMap.get(sos.getIdSecurityaccount()).getIdSecuritycashAccount());
      }
      em.persist(so);
      standingOrderMap.put(oldId, so);
    }
    em.flush();
    return standingOrderMap;
  }

  /**
   * Copies all watchlists from the source tenant. Creates new Watchlist instances for the target tenant and copies the
   * security/currency-pair associations, without the instruments the target tenant cannot read, such as instruments
   * private to the source tenant. Does not use {@code em.clear()} because the security list must remain managed for the
   * many-to-many join table insert.
   *
   * @param sourceIdTenant the source tenant ID
   * @param targetIdTenant the target tenant ID
   * @return map from source watchlist ID to the newly persisted target Watchlist
   */
  private Map<Integer, Watchlist> copyWatchlist(Integer sourceIdTenant, Integer targetIdTenant) {
    Map<Integer, Watchlist> watchlistMap = new HashMap<>();
    TypedQuery<Watchlist> q = em.createQuery("SELECT c FROM Watchlist c WHERE c.idTenant = ?1", Watchlist.class);
    List<Watchlist> watchlists = q.setParameter(1, sourceIdTenant).getResultList();
    for (Watchlist watchlist : watchlists) {
      Integer id = watchlist.getId();
      Watchlist watchlistNew = new Watchlist(targetIdTenant, watchlist.getName());
      List<Securitycurrency<?>> securities = new ArrayList<>();
      watchlist.getSecuritycurrencyList().stream()
          .filter(sc -> performanceBenchmarkService.isReadable(sc.getIdSecuritycurrency(), targetIdTenant))
          .forEach(securities::add);
      watchlistNew.setSecuritycurrencyList(securities);
      em.persist(watchlistNew);
      watchlistMap.put(id, watchlistNew);
    }
    em.flush();
    return watchlistMap;
  }

  /** Copies definitions, mapping watchlists and dropping benchmarks private to the source tenant. */
  private void copyWatchlistIndicatorColumn(Integer sourceIdTenant, Integer targetIdTenant,
      Map<Integer, Watchlist> watchlistMap) {
    for (var source : indicatorColumns.findByIdTenantOrderByUiOrder(sourceIdTenant)) {
      var copy = new WatchlistIndicatorColumn();
      copy.setIdTenant(targetIdTenant);
      copy.setIdWatchlists(
          source.getIdWatchlists().stream().map(id -> watchlistMap.get(id).getId()).collect(Collectors.toSet()));
      copy.setShowInTable(source.isShowInTable());
      copy.setShowInExpansion(source.isShowInExpansion());
      copy.setLabel(source.getLabel());
      copy.setExpression(source.getExpression());
      copy.setResultType(source.getResultType());
      copy.setDecimals(source.getDecimals());
      copy.setLowerMark(source.getLowerMark());
      copy.setUpperMark(source.getUpperMark());
      copy.setMarkColors(source.getMarkColors());
      copy.setUiOrder(source.getUiOrder());
      Integer benchmark = source.getIdBenchmark();
      Security security = benchmark == null ? null : em.find(Security.class, benchmark);
      if (security != null && security.getIdTenantPrivate() != null
          && !targetIdTenant.equals(security.getIdTenantPrivate()))
        benchmark = null;
      copy.setIdBenchmark(benchmark);
      em.persist(copy);
    }
    em.flush();
  }

  @org.springframework.beans.factory.annotation.Autowired
  private WatchlistIndicatorColumnJpaRepository indicatorColumns;

  /**
   * Copies all correlation sets from the source tenant, preserving the security/currency-pair associations and
   * date/sampling configuration.
   *
   * @param sourceIdTenant the source tenant ID
   * @param targetIdTenant the target tenant ID
   */
  private void copyCorrelationSet(Integer sourceIdTenant, Integer targetIdTenant) {
    TypedQuery<CorrelationSet> q = em.createQuery("SELECT c FROM CorrelationSet c WHERE c.idTenant = ?1",
        CorrelationSet.class);
    List<CorrelationSet> correlationSetList = q.setParameter(1, sourceIdTenant).getResultList();
    for (CorrelationSet cs : correlationSetList) {
      CorrelationSet correlationSetNew = new CorrelationSet(targetIdTenant, cs.getName(), null, cs.getDateFrom(),
          cs.getDateTo(), cs.getSamplingPeriod().getValue(), cs.getRolling(), cs.isAdjustCurrency());
      List<Securitycurrency<?>> securities = new ArrayList<>();
      securities.addAll(cs.getSecuritycurrencyList());
      correlationSetNew.setSecuritycurrencyList(securities);
      em.persist(correlationSetNew);
    }
    em.flush();
  }

  /**
   * Copies general UDF metadata definitions from the source user to the target user.
   *
   * @param sourceIdUser the source user ID
   * @param targetIdUser the target user ID
   * @return map from source UDF metadata ID to the newly generated target UDF metadata ID
   */
  private Map<Integer, Integer> copyUDFMetadataGeneral(Integer sourceIdUser, Integer targetIdUser) {
    Map<Integer, Integer> fieldMap = new HashMap<>();
    TypedQuery<UDFMetadataGeneral> q = em.createQuery("SELECT u FROM UDFMetadataGeneral u WHERE u.idUser = ?1",
        UDFMetadataGeneral.class);

    List<UDFMetadataGeneral> udfMgList = q.setParameter(1, sourceIdUser).getResultList();
    for (UDFMetadataGeneral u : udfMgList) {
      UDFMetadataGeneral uDFMetadataGeneral = new UDFMetadataGeneral(u.getEntity(), targetIdUser,
          u.getUdfSpecialTypeAsByte(), u.getDescription(), u.getDescriptionHelp(), u.getUdfDataType(), u.getFieldSize(),
          u.getUiOrder());
      em.persist(uDFMetadataGeneral);
      fieldMap.put(u.getIdUDFMetadata(), uDFMetadataGeneral.getIdUDFMetadata());
    }
    em.flush();
    return fieldMap;
  }

  /**
   * Copies security-specific UDF metadata definitions from the source user to the target user. Updates {@code fieldMap}
   * in-place with the new mappings.
   *
   * @param fieldMap     map from source UDF metadata ID to target UDF metadata ID (updated in-place)
   * @param sourceIdUser the source user ID
   * @param targetIdUser the target user ID
   */
  private void copyUDFMetadataSecurity(Map<Integer, Integer> fieldMap, Integer sourceIdUser, Integer targetIdUser) {
    TypedQuery<UDFMetadataSecurity> q = em.createQuery("SELECT u FROM UDFMetadataSecurity u WHERE idUser = ?1",
        UDFMetadataSecurity.class);
    List<UDFMetadataSecurity> udfMgList = q.setParameter(1, sourceIdUser).getResultList();
    for (UDFMetadataSecurity u : udfMgList) {
      UDFMetadataSecurity uDFMetadataSecurity = new UDFMetadataSecurity(u.getCategoryTypes(),
          u.getSpecialInvestmentInstruments(), targetIdUser, u.getUdfSpecialTypeAsByte(), u.getDescription(),
          u.getDescriptionHelp(), u.getUdfDataType(), u.getFieldSize(), u.getUiOrder());
      uDFMetadataSecurity.setFillSource(u.getFillSource());
      uDFMetadataSecurity.setFillRule(u.getFillRule());
      uDFMetadataSecurity.setFillRuleVersion(u.getFillRuleVersion());
      em.persist(uDFMetadataSecurity);
      fieldMap.put(u.getIdUDFMetadata(), uDFMetadataSecurity.getIdUDFMetadata());
    }
    em.flush();
  }

  /**
   * Copies UDF data rows from the source user to the target user, remapping field ID references in the JSON values map
   * using {@code fieldMap}.
   *
   * @param fieldMap     map from source UDF metadata ID to target UDF metadata ID
   * @param sourceIdUser the source user ID
   * @param targetIdUser the target user ID
   */
  private void copyUDFData(Map<Integer, Integer> fieldMap, Integer sourceIdUser, Integer targetIdUser) {
    TypedQuery<UDFData> q = em.createQuery("SELECT u FROM UDFData u WHERE u.uDFDataKey.idUser = ?1", UDFData.class);
    List<UDFData> udfDataList = q.setParameter(1, sourceIdUser).getResultList();
    for (UDFData u : udfDataList) {
      Map<String, Object> jvNew = u.getJsonValues().entrySet().stream()
          .filter(e -> fieldMap.containsKey(Integer.parseInt(e.getKey().substring(1))))
          .collect(Collectors.toMap(
              e -> BaseConstants.UDF_FIELD_PREFIX + fieldMap.get(Integer.parseInt(e.getKey().substring(1))),
              e -> e.getValue()));
      UDFData uDFData = new UDFData(
          new UDFDataKey(targetIdUser, u.getuDFDataKey().getEntity(), u.getuDFDataKey().getIdEntity()), jvNew);
      em.persist(uDFData);
    }
    em.flush();
    for (var field : em
        .createQuery("SELECT m FROM UDFMetadata m WHERE m.idUser = ?1 AND m.shareMode <> 0", UDFMetadata.class)
        .setParameter(1, sourceIdUser).getResultList()) {
      for (var value : em
          .createQuery("SELECT d FROM UDFDataShared d WHERE d.id.idUDFMetadata = ?1", UDFDataShared.class)
          .setParameter(1, field.getId()).getResultList()) {
        UDFDataKey key = new UDFDataKey(targetIdUser, value.getEntity(), value.getId().getIdEntity());
        UDFData target = em.find(UDFData.class, key);
        if (target == null) {
          target = new UDFData(key, new HashMap<>());
          em.persist(target);
        }
        target.getJsonValues().put(BaseConstants.UDF_FIELD_PREFIX + fieldMap.get(field.getId()),
            UDFSharedValueHelper.toJsonValue(value.getFieldValue(), field.getUdfDataType()));
      }
    }
    em.flush();
  }

  /**
   * Copies the fill rows of the automatically filled security fields from the source user, so that the copied values
   * stay automatic. The rows keep their security and get the ID of the copied field from {@code fieldMap}.
   *
   * @param fieldMap     map from source UDF metadata ID to target UDF metadata ID
   * @param sourceIdUser the source user ID
   */
  private void copyUDFDataFill(Map<Integer, Integer> fieldMap, Integer sourceIdUser) {
    TypedQuery<UDFDataFill> q = em.createQuery(
        "SELECT f FROM UDFDataFill f, UDFMetadataSecurity u WHERE f.id.idUDFMetadata = u.idUDFMetadata AND u.idUser = ?1",
        UDFDataFill.class);
    for (UDFDataFill f : q.setParameter(1, sourceIdUser).getResultList()) {
      UDFDataFill copy = new UDFDataFill(
          new UDFDataFillKey(fieldMap.get(f.getId().getIdUDFMetadata()), f.getId().getIdEntity()));
      copy.setFillSource(f.getFillSource());
      copy.setFillState(f.getFillState());
      copy.setRuleVersion(f.getRuleVersion());
      copy.setFilledValue(f.getFilledValue());
      copy.setSourceUrl(f.getSourceUrl());
      copy.setCheckedTime(f.getCheckedTime());
      em.persist(copy);
    }
    em.flush();
  }

  /**
   * Copies all transactions from the source tenant, remapping tenant-specific FKs:
   * <ul>
   * <li>{@code cashaccount} — remapped via {@code cashaccoutMap}</li>
   * <li>{@code idSecurityaccount} — remapped via {@code securityaccountMap}</li>
   * <li>{@code idStandingOrder} — remapped via {@code standingOrderMap} (set to null if not found)</li>
   * <li>{@code connectedIdTransaction} — remapped using a two-pass algorithm: the first pass resolves backward
   * references (connected transaction already copied), while forward references are deferred to the second pass</li>
   * </ul>
   * Global references ({@code security}, {@code idCurrencypair}) are left unchanged. The references to a security
   * transfer and a security-action application are persisted as null; {@link #copySecurityTransfer} and
   * {@link #copySecurityActionApplication} set them once the copied rows exist.
   *
   * @param sourceIdTenant     the source tenant ID
   * @param targetIdTenant     the target tenant ID
   * @param securityaccountMap mapping from source security account IDs to target Securityaccount entities
   * @param cashaccoutMap      mapping from source cash account IDs to target Cashaccount entities
   * @param standingOrderMap   mapping from source standing order IDs to target StandingOrder entities
   * @return map from source transaction ID to the persisted target Transaction, with the source references to a
   *         transfer and an application kept in {@link #sourceTransferAndApplication}
   */
  private Map<Integer, Transaction> copyTransaction(Integer sourceIdTenant, Integer targetIdTenant,
      Map<Integer, Securityaccount> securityaccountMap, Map<Integer, Cashaccount> cashaccoutMap,
      Map<Integer, StandingOrder> standingOrderMap) {
    Map<Integer, Transaction> transactionReMap = new HashMap<>();
    List<Transaction> newNotFinishedList = new ArrayList<>();
    Map<Integer, Integer> connectIdToIdMap = new HashMap<>();
    TypedQuery<Transaction> q = em
        .createQuery("SELECT t from Transaction t where t.idTenant = ?1 ORDER BY t.transactionTime", Transaction.class);
    List<Transaction> transactionList = q.setParameter(1, sourceIdTenant).getResultList();
    em.clear();
    sourceTransferAndApplication.clear();
    for (Transaction transaction : transactionList) {
      Integer idSource = transaction.getId();
      sourceTransferAndApplication.put(idSource,
          new Integer[] { transaction.getIdSecurityTransfer(), transaction.getIdSecurityActionApp() });
      transaction.setIdSecurityTransfer(null);
      transaction.setIdSecurityActionApp(null);
      transaction.setIdTenant(targetIdTenant);
      transaction.setIdTransaction(null);
      transaction.setCashaccount(cashaccoutMap.get(transaction.getCashaccount().getIdSecuritycashAccount()));
      if (transaction.getIdSecurityaccount() != null) {
        transaction.setIdSecurityaccount(
            securityaccountMap.get(transaction.getIdSecurityaccount()).getIdSecuritycashAccount());
      }

      if (transaction.getIdStandingOrder() != null) {
        StandingOrder mapped = standingOrderMap.get(transaction.getIdStandingOrder());
        transaction.setIdStandingOrder(mapped != null ? mapped.getIdStandingOrder() : null);
      }

      if (transaction.getConnectedIdTransaction() != null) {
        Transaction connectedConnection = transactionReMap.get(transaction.getConnectedIdTransaction());
        if (connectedConnection == null) {
          newNotFinishedList.add(transaction);
          transaction.setConnectedIdTransaction(null);
        } else {
          transaction.setConnectedIdTransaction(connectedConnection.getIdTransaction());
        }
      }

      em.persist(transaction);
      transactionReMap.put(idSource, transaction);
      if (transaction.getConnectedIdTransaction() != null) {
        connectIdToIdMap.put(transaction.getConnectedIdTransaction(), transaction.getIdTransaction());
      }
    }

    for (Transaction transaction : newNotFinishedList) {
      transaction.setConnectedIdTransaction(connectIdToIdMap.get(transaction.getIdTransaction()));
      em.persist(transaction);
    }
    em.flush();
    return transactionReMap;
  }

  /**
   * Source references of the copied transactions to a security transfer (index 0) and a security-action application
   * (index 1), keyed by source transaction ID. Filled by {@link #copyTransaction}, read by the two following steps.
   */
  private final Map<Integer, Integer[]> sourceTransferAndApplication = new HashMap<>();

  /**
   * Copies the security transfers of the source tenant. Accounts and the two booked transactions are remapped; the
   * security, date, units, quotation and note stay. The copied transactions of each transfer then point to the copy.
   *
   * @param sourceIdTenant     the source tenant ID
   * @param targetIdTenant     the target tenant ID
   * @param securityaccountMap mapping from source security account IDs to target Securityaccount entities
   * @param transactionMap     mapping from source transaction IDs to target Transaction entities
   */
  private void copySecurityTransfer(Integer sourceIdTenant, Integer targetIdTenant,
      Map<Integer, Securityaccount> securityaccountMap, Map<Integer, Transaction> transactionMap) {
    List<SecurityTransfer> transfers = em
        .createQuery("SELECT t FROM SecurityTransfer t WHERE t.idTenant = ?1", SecurityTransfer.class)
        .setParameter(1, sourceIdTenant).getResultList();
    Map<Integer, Integer> transferMap = new HashMap<>();
    for (SecurityTransfer source : transfers) {
      SecurityTransfer copy = new SecurityTransfer();
      copy.setIdTenant(targetIdTenant);
      copy.setSecurity(source.getSecurity());
      copy.setIdSecurityaccountSource(
          securityaccountMap.get(source.getIdSecurityaccountSource()).getIdSecuritycashAccount());
      copy.setIdSecurityaccountTarget(
          securityaccountMap.get(source.getIdSecurityaccountTarget()).getIdSecuritycashAccount());
      copy.setTransferDate(source.getTransferDate());
      copy.setUnits(source.getUnits());
      copy.setQuotation(source.getQuotation());
      copy.setIdTransactionSell(mappedTransactionId(transactionMap, source.getIdTransactionSell()));
      copy.setIdTransactionBuy(mappedTransactionId(transactionMap, source.getIdTransactionBuy()));
      copy.setNote(source.getNote());
      copy.setCreationTime(source.getCreationTime());
      em.persist(copy);
      transferMap.put(source.getIdSecurityTransfer(), copy.getIdSecurityTransfer());
    }
    em.flush();
    linkCopiedTransactions(transactionMap, 0, transferMap);
  }

  /**
   * Copies the security-action applications of the source tenant. The booked transactions are remapped; the action,
   * the time of application and the reversal flag stay. The copied transactions of each application, including the
   * legs of a spin-off, then point to the copy.
   *
   * @param sourceIdTenant the source tenant ID
   * @param targetIdTenant the target tenant ID
   * @param transactionMap mapping from source transaction IDs to target Transaction entities
   */
  private void copySecurityActionApplication(Integer sourceIdTenant, Integer targetIdTenant,
      Map<Integer, Transaction> transactionMap) {
    List<SecurityActionApplication> applications = em
        .createQuery("SELECT a FROM SecurityActionApplication a WHERE a.idTenant = ?1", SecurityActionApplication.class)
        .setParameter(1, sourceIdTenant).getResultList();
    Map<Integer, Integer> applicationMap = new HashMap<>();
    for (SecurityActionApplication source : applications) {
      SecurityActionApplication copy = new SecurityActionApplication();
      copy.setIdTenant(targetIdTenant);
      copy.setSecurityAction(source.getSecurityAction());
      copy.setIdTransactionSell(mappedTransactionId(transactionMap, source.getIdTransactionSell()));
      copy.setIdTransactionBuy(mappedTransactionId(transactionMap, source.getIdTransactionBuy()));
      copy.setAppliedTime(source.getAppliedTime());
      copy.setReversed(source.isReversed());
      em.persist(copy);
      applicationMap.put(source.getIdSecurityActionApp(), copy.getIdSecurityActionApp());
    }
    em.flush();
    linkCopiedTransactions(transactionMap, 1, applicationMap);
  }

  private static Integer mappedTransactionId(Map<Integer, Transaction> transactionMap, Integer idSourceTransaction) {
    Transaction copy = idSourceTransaction == null ? null : transactionMap.get(idSourceTransaction);
    return copy == null ? null : copy.getIdTransaction();
  }

  /**
   * Sets the reference of every copied transaction whose source referenced a transfer (index 0) or an application
   * (index 1) to the copy of that row. The transactions are still managed, so the change is flushed as an update.
   */
  private void linkCopiedTransactions(Map<Integer, Transaction> transactionMap, int index,
      Map<Integer, Integer> rowMap) {
    for (Map.Entry<Integer, Integer[]> entry : sourceTransferAndApplication.entrySet()) {
      Integer idSourceRow = entry.getValue()[index];
      if (idSourceRow != null) {
        Transaction copy = transactionMap.get(entry.getKey());
        if (index == 0) {
          copy.setIdSecurityTransfer(rowMap.get(idSourceRow));
        } else {
          copy.setIdSecurityActionApp(rowMap.get(idSourceRow));
        }
      }
    }
    em.flush();
  }

  /**
   * Gives the target tenant the settings of the source tenant: name, currency, tax and report settings, closing date,
   * cost basis method and report logo. The benchmark is taken when the target may read it. The performance watchlist is
   * always written, as the copy of the source's watchlist or as null, and the algorithmic top level becomes null.
   *
   * @param sourceIdTenant the source tenant ID
   * @param targetIdTenant the target tenant ID
   * @param watchlistMap   mapping from source watchlist IDs to target Watchlist entities
   */
  private void updateTenantReference(Integer sourceIdTenant, Integer targetIdTenant,
      Map<Integer, Watchlist> watchlistMap) {
    Tenant sourceTenant = em.find(Tenant.class, sourceIdTenant);
    Integer idBenchmark = performanceBenchmarkService.isReadable(sourceTenant.getIdBenchmark(), targetIdTenant)
        ? sourceTenant.getIdBenchmark()
        : null;
    Watchlist watchlist = watchlistMap.get(sourceTenant.getIdWatchlistPerformance());
    em.flush();
    tenantJpaRepository.copyDemoSettings(sourceIdTenant, targetIdTenant, idBenchmark,
        watchlist == null ? null : watchlist.getIdWatchlist());
  }

}
