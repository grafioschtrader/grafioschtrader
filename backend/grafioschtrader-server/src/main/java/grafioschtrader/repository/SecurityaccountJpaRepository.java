package grafioschtrader.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.UpdateQuery;
import grafiosch.rest.UpdateCreateDeleteWithTenantJpaRepository;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Securityaccount;

public interface SecurityaccountJpaRepository extends JpaRepository<Securityaccount, Integer>,
    SecurityaccountJpaRepositoryCustom, UpdateCreateDeleteWithTenantJpaRepository<Securityaccount> {

  Securityaccount findByIdSecuritycashAccountAndIdTenant(Integer idSecuritycashAccount, Integer idTenant);

  List<Securityaccount> findByIdTenant(Integer idTenant);

//  @Query("SELECT s FROM Securityaccount s, Portfolio p WHERE p.name = ?1 AND s.name = ?2")
//  Securityaccount findByPortfolioNameAndName(String portfolioName, String name);

  @Transactional
  @Modifying
  void deleteByPortfolio(Portfolio portfolio);

  @Query("Select DISTINCT(s) FROM Securityaccount s, Portfolio p  WHERE p.idTenant = ?1")
  List<Securityaccount> findByIdTentand(Integer idTenant);

  List<Securityaccount> findByPortfolio_IdPortfolioAndIdTenant(Integer idPortfolio, Integer idTenant);

  /**
   * Named query Securityaccount.findForCustodyByIdTenantIn: the securities accounts of the given tenants with their
   * portfolio and trading platform plan fetched, so the caller can resolve the fee model and build a label without
   * further queries.
   *
   * @param idTenants the tenants whose accounts are read; must not be empty
   * @return the securities accounts, unordered
   */
  @Query(name = "Securityaccount.findForCustodyByIdTenantIn")
  List<Securityaccount> findForCustodyByIdTenantIn(List<Integer> idTenants);

  /**
   * The portfolio of every security account of a tenant, without loading the accounts as entities.
   *
   * @param idTenant the tenant
   * @return pairs of security account id and portfolio id
   */
  @Query("SELECT s.idSecuritycashAccount, s.portfolio.idPortfolio FROM Securityaccount s WHERE s.idTenant = ?1")
  List<Object[]> getIdSecurityaccountAndIdPortfolioByIdTenant(Integer idTenant);

  @UpdateQuery(value = "DELETE FROM Securityaccount s WHERE s.idSecuritycashAccount = ?1 AND s.idTenant = ?2")
  int deleteSecurityaccount(Integer idSecuritycashAccount, Integer idTenant);
}
