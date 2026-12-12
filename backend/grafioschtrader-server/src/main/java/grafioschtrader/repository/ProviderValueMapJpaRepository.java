package grafioschtrader.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import grafioschtrader.entities.ProviderValueMap;
import grafioschtrader.entities.ProviderValueMap.ProviderValueMapKey;

/** Administrator mapping of a provider key in one dataset to a sector, a holding type or a MIC. */
public interface ProviderValueMapJpaRepository extends JpaRepository<ProviderValueMap, ProviderValueMapKey> {

  List<ProviderValueMap> findBySource(byte source);
}
