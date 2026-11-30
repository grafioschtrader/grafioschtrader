package grafiosch.repository;

import org.springframework.data.repository.NoRepositoryBean;

import grafiosch.entities.GNetConfig;
import grafiosch.rest.UpdateCreateJpaRepository;

/**
 * Base repository interface for GNetConfig entities used by the library handler infrastructure.
 */
@NoRepositoryBean
public interface GNetConfigJpaRepositoryBase
    extends UpdateCreateJpaRepository<GNetConfig>, GNetConfigJpaRepositoryCustom {
}
