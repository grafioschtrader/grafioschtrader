package grafioschtrader.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import grafioschtrader.entities.FundBondHolding;

/** Debt holdings stored together with the sector profile of their fund. */
public interface FundBondHoldingJpaRepository extends JpaRepository<FundBondHolding, FundBondHolding.Key> {

  List<FundBondHolding> findByIdSecuritycurrency(Integer idSecuritycurrency);

  /** Debt holdings of the readable funds in one report. */
  List<FundBondHolding> findByIdSecuritycurrencyIn(Collection<Integer> ids);

  boolean existsByIdSecuritycurrency(Integer idSecuritycurrency);
}
