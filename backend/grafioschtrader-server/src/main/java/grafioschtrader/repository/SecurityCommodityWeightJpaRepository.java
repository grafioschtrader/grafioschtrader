package grafioschtrader.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import grafioschtrader.entities.SecurityCommodityWeight;
import grafioschtrader.entities.SecurityCommodityWeight.SecurityCommodityWeightKey;

/** Published commodity group and commodity type weights of commodity securities. */
public interface SecurityCommodityWeightJpaRepository
    extends JpaRepository<SecurityCommodityWeight, SecurityCommodityWeightKey> {

  List<SecurityCommodityWeight> findByIdSecuritycurrency(Integer idSecuritycurrency);

  List<SecurityCommodityWeight> findByIdSecuritycurrencyIn(Collection<Integer> ids);
}
