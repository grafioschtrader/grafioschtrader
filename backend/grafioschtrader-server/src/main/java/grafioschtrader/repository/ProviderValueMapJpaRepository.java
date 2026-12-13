package grafioschtrader.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import grafioschtrader.entities.ProviderValueMap;
import grafioschtrader.entities.ProviderValueMap.ProviderValueMapKey;

/** Administrator mapping of a provider key in one dataset to a sector, a holding type or a MIC. */
public interface ProviderValueMapJpaRepository extends JpaRepository<ProviderValueMap, ProviderValueMapKey> {

  List<ProviderValueMap> findBySource(byte source);

  /**
   * Reads the mappings of the given provider datasets. The sector reports derive from them the taxonomy family a
   * provider uses for its aggregated sector lists.
   *
   * @param datasets provider datasets used for aggregate distributions
   * @return the mappings carrying the taxonomy of each provider
   */
  List<ProviderValueMap> findByDatasetIn(List<String> datasets);
}
