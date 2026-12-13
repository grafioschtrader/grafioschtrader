package grafioschtrader.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import grafioschtrader.entities.SecuritySectorWeight;
import grafioschtrader.entities.SecuritySectorWeight.SecuritySectorWeightKey;

/** Fraction of a security assigned to one sector, including the residual categories. */
public interface SecuritySectorWeightJpaRepository
    extends JpaRepository<SecuritySectorWeight, SecuritySectorWeightKey> {

  List<SecuritySectorWeight> findByIdSecuritycurrency(Integer idSecuritycurrency);

  /**
   * Reads the published sector weights of all securities of one report in a single query.
   *
   * @param ids securities in one report
   * @return their published weights including both residual categories
   */
  List<SecuritySectorWeight> findByIdSecuritycurrencyIn(Collection<Integer> ids);
}
