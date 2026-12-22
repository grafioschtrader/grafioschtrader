package grafioschtrader.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.SecuritySectorConfig;
import jakarta.persistence.LockModeType;

/** Replication, proxy and issuer decisions for a security. */
public interface SecuritySectorConfigJpaRepository extends JpaRepository<SecuritySectorConfig, Integer> {

  /**
   * Named query SecuritySectorConfig.findScopeIds. Include every instrument type and add references separately.
   *
   * @param today reference date of the weekly run
   * @return active securities in a watchlist or with a transaction, including those without a configuration
   */
  @Query(nativeQuery = true)
  List<Integer> findScopeIds(LocalDate today);

  /** Pending requests survive an overlapping task and are independent of the current watchlist scope. */
  @Query("SELECT c.idSecuritycurrency FROM SecuritySectorConfig c WHERE c.refreshRequestedTime IS NOT NULL "
      + "ORDER BY c.idSecuritycurrency")
  List<Integer> findRequestedIds();

  /** Serialises publication with security edits and manual decisions on the same instrument. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT p FROM SecuritySectorConfig p WHERE p.idSecuritycurrency = ?1")
  Optional<SecuritySectorConfig> findForUpdate(Integer idSecuritycurrency);

  /** Direct dependants, including those waiting for a first publication of the target. */
  List<SecuritySectorConfig> findByIdProxySecuritycurrencyIn(Collection<Integer> targets);

  /**
   * Securities that may supply the composition of another security, for the proxy picker of the sector panel.
   *
   * Named query: SecuritySectorConfig.findProxyCandidates
   *
   * @param audience  private tenant of the receiving security; null admits public securities only
   * @param idOwner   receiving security, never a candidate itself
   * @param pattern   LIKE pattern over name and ISIN
   * @param physical  value of Replication.PHYSICAL
   * @param connector value of DecisionOrigin.CONNECTOR
   * @param admin     value of DecisionOrigin.ADMIN
   * @param maxRows   maximum number of rows
   * @return rows of id, name, ISIN and currency, ordered by name
   */
  @Query(nativeQuery = true)
  List<Object[]> findProxyCandidates(Integer audience, Integer idOwner, String pattern, byte physical, byte connector,
      byte admin, int maxRows);

  /**
   * Commodity securities that may act as a terminal proxy target for another commodity security.
   *
   * Named query: SecuritySectorConfig.findCommodityProxyCandidates
   *
   * @param audience            private tenant of the receiving security; null admits public securities only
   * @param idOwner             receiving security, never a candidate itself
   * @param pattern             LIKE pattern over name and ISIN
   * @param commoditiesCategory value of AssetclassType.COMMODITIES
   * @param cfdInstrument       value of SpecialInvestmentInstruments.CFD
   * @param proxySource         value of SectorSource.PROXY
   * @param maxRows             maximum number of rows
   * @return rows of id, name, ISIN and currency, ordered by name
   */
  @Query(nativeQuery = true)
  List<Object[]> findCommodityProxyCandidates(Integer audience, Integer idOwner, String pattern,
      byte commoditiesCategory, byte cfdInstrument, byte proxySource, int maxRows);

  /**
   * Public funds with published holdings whose replication is still unknown, for the confirmation list of the
   * administrator. The value held over all tenants is converted with the last rate of the currency pair into the given
   * currency; a missing pair yields null and sorts last.
   *
   * Named query: SecuritySectorConfig.findReplicationCandidates
   *
   * @param currency     reporting currency of the administrator's tenant
   * @param unknown      value of Replication.UNKNOWN
   * @param holdingsKind value of CompositionKind.HOLDINGS
   * @return rows of id, name, ISIN, currency, replication origin, as-of date and held value, largest value first
   */
  @Query(nativeQuery = true)
  List<Object[]> findReplicationCandidates(String currency, byte unknown, byte holdingsKind);

  /**
   * Named query SecuritySectorConfig.requestMappingRefresh. Queue funds whose last attempt recorded the source, dataset
   * and key as unmapped. Bond rows and unidentified positions have no stored equity holding to recalculate.
   */
  @Transactional
  @Modifying
  @Query(nativeQuery = true)
  int requestMappingRefresh(byte source, String dataset, String key, LocalDateTime requestedTime);

  /**
   * Named query SecuritySectorConfig.requestCommoditySourceRefresh. Queue non-protected commodity securities whose
   * current profile comes from the updated mapping source so re-mapped keys take effect on the next refresh.
   */
  @Transactional
  @Modifying
  @Query(nativeQuery = true)
  int requestCommoditySourceRefresh(byte source, byte commoditiesCategory, byte manualSource, byte holdingsFileSource,
      LocalDateTime requestedTime);
}
