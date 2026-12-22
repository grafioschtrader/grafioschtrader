package grafioschtrader.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import grafioschtrader.entities.FundBondHolding;

/** Debt holdings stored together with the sector profile of their fund. */
public interface FundBondHoldingJpaRepository extends JpaRepository<FundBondHolding, FundBondHolding.Key> {

  List<FundBondHolding> findByIdSecuritycurrency(Integer idSecuritycurrency);

  /** Debt holdings of the readable funds in one report. */
  List<FundBondHolding> findByIdSecuritycurrencyIn(Collection<Integer> ids);

  /**
   * Named query FundBondHolding.countIssuers.
   *
   * @param funds funds with holdings
   * @return rows of fund id, number of bond rows, and how many of them have a key built from a CUSIP instead of a name
   */
  @Query(nativeQuery = true)
  List<Object[]> countIssuers(Collection<Integer> funds);

  boolean existsByIdSecuritycurrency(Integer idSecuritycurrency);
}
