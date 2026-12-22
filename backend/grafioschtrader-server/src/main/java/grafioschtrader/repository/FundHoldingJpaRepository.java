package grafioschtrader.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import grafioschtrader.entities.FundHolding;
import grafioschtrader.entities.FundHolding.FundHoldingKey;

/** Net and gross weights of one identified equity issue in a fund. */
public interface FundHoldingJpaRepository extends JpaRepository<FundHolding, FundHoldingKey> {

  List<FundHolding> findByIdSecuritycurrency(Integer idSecuritycurrency);

  boolean existsByIdSecuritycurrency(Integer idSecuritycurrency);

  /** Compositions of several held instruments for one look-through report. */
  List<FundHolding> findByIdSecuritycurrencyIn(Collection<Integer> idSecuritycurrencies);

  /**
   * Named query FundHolding.countNameable. An issue without ISIN whose listings are all blocked has no public
   * identifier.
   *
   * @param funds funds with holdings
   * @return rows of fund id and number of holdings that have an ISIN or an unblocked listing, without empty funds
   */
  @Query(nativeQuery = true)
  List<Object[]> countNameable(Collection<Integer> funds);

  List<FundHolding> findByIdEquityIssue(Integer idEquityIssue);

  /**
   * Named query FundHolding.countOtherPrivateHoldings. The tenant lock serialises replacements of different funds.
   *
   * @param tenant owner of the private instruments
   * @param fund   security whose current holdings will be replaced
   * @return stored positions of all other private instruments of the tenant
   */
  @Query(nativeQuery = true)
  long countOtherPrivateHoldings(Integer tenant, Integer fund);
}
