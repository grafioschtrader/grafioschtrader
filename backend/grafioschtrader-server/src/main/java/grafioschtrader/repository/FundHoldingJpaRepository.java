package grafioschtrader.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import grafioschtrader.entities.FundHolding;
import grafioschtrader.entities.FundHolding.FundHoldingKey;

/** Net and gross weights of one identified equity issue in a fund. */
public interface FundHoldingJpaRepository extends JpaRepository<FundHolding, FundHoldingKey> {

  List<FundHolding> findByIdSecuritycurrency(Integer idSecuritycurrency);

  boolean existsByIdSecuritycurrency(Integer idSecuritycurrency);

  List<FundHolding> findByIdEquityIssue(Integer idEquityIssue);
}
