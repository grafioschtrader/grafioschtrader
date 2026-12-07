package grafioschtrader.repository;

import java.util.List;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.EntityGraph.EntityGraphType;
import org.springframework.data.jpa.repository.JpaRepository;

import grafiosch.rest.UpdateCreateJpaRepository;
import grafioschtrader.entities.Tenant;

public interface TenantJpaRepository
    extends JpaRepository<Tenant, Integer>, TenantJpaRepositoryCustom, UpdateCreateJpaRepository<Tenant> {

  @EntityGraph(value = "graph.tenant.portfolios", type = EntityGraphType.FETCH)
  Tenant findByTenantName(String tenantName);

  List<Tenant> findByTenantKindType(byte tenantKindType);

  List<Tenant> findByIdParentTenant(Integer idParentTenant);

  int countByIdParentTenant(Integer idParentTenant);

  /** Serializes monitoring assignment, preference changes and hierarchy deletion for a tenant. */
  @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
  @org.springframework.data.jpa.repository.Query("SELECT t FROM Tenant t WHERE t.idTenant = ?1")
  java.util.Optional<Tenant> lockMonitoringTenant(Integer idTenant);

  /**
   * Sets the benchmark of the client view, which is also the default of every portfolio without its own benchmark. The
   * only write path of the column; a save of the tenant itself never copies it.
   *
   * @param idTenant    the tenant of the authenticated user
   * @param idBenchmark the benchmark instrument, null to remove it
   * @return the number of updated rows, 1 for an existing tenant
   */
  @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true)
  @org.springframework.data.jpa.repository.Query("UPDATE Tenant t SET t.idBenchmark = ?2 WHERE t.idTenant = ?1")
  int updateIdBenchmark(Integer idTenant, Integer idBenchmark);

  /**
   * Gives a demo tenant the settings of its source tenant during the nightly demo reset. Copies name, currency, tax and
   * report settings, closing date, cost basis method and the report logo, which the JPA mapping deliberately leaves
   * out; the algorithmic top level becomes NULL because algorithmic data is never copied. Identity, creator, kind,
   * parent and simulation columns stay.
   *
   * Named query: Tenant.copyDemoSettings
   *
   * @param sourceIdTenant         the source tenant
   * @param targetIdTenant         the demo tenant
   * @param idBenchmark            the benchmark of the source when the demo tenant may read it, otherwise null
   * @param idWatchlistPerformance the copy of the source's performance watchlist, or null when it has none
   * @return the number of updated rows, 1 for an existing pair
   */
  @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = true)
  @org.springframework.data.jpa.repository.Query(nativeQuery = true)
  int copyDemoSettings(Integer sourceIdTenant, Integer targetIdTenant, Integer idBenchmark,
      Integer idWatchlistPerformance);

  /**
   * Counts the transactions of a tenant on instruments private to that same tenant. A demo source must have none: the
   * demo account cannot read such an instrument, so its copied transactions would refer to something it cannot see.
   *
   * Named query: Tenant.countTransactionsOnOwnPrivateInstruments
   *
   * @param idTenant the source tenant
   * @return the number of such transactions
   */
  @org.springframework.data.jpa.repository.Query(nativeQuery = true)
  int countTransactionsOnOwnPrivateInstruments(Integer idTenant);

}
