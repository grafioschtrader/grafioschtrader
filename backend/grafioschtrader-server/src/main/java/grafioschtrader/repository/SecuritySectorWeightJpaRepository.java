package grafioschtrader.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import grafioschtrader.entities.SecuritySectorWeight;
import grafioschtrader.entities.SecuritySectorWeight.SecuritySectorWeightKey;

/** Fraction of a security assigned to one sector, including the residual categories. */
public interface SecuritySectorWeightJpaRepository
    extends JpaRepository<SecuritySectorWeight, SecuritySectorWeightKey> {

  List<SecuritySectorWeight> findByIdSecuritycurrency(Integer idSecuritycurrency);
}
