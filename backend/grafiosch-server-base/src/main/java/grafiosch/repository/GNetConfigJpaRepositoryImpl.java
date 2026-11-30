package grafiosch.repository;

import java.lang.annotation.Annotation;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;

import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.entities.GNetConfig;

/**
 * Implementation of GNetConfigJpaRepositoryCustom. Handles selective attribute updates for GNetConfig, allowing only
 * the connectionTimeout field to be modified (marked with @PropertyAlwaysUpdatable).
 */
public class GNetConfigJpaRepositoryImpl extends BaseRepositoryImpl<GNetConfig>
    implements GNetConfigJpaRepositoryCustom {

  @Autowired
  private GNetConfigJpaRepositoryBase gnetConfigJpaRepository;

  @Override
  public GNetConfig saveOnlyAttributes(GNetConfig newEntity, GNetConfig existingEntity,
      Set<Class<? extends Annotation>> updatePropertyLevelClasses) throws Exception {
    return RepositoryHelper.saveOnlyAttributes(gnetConfigJpaRepository, newEntity, existingEntity,
        updatePropertyLevelClasses);
  }

  @Override
  public Set<Class<? extends Annotation>> getUpdatePropertyLevels(GNetConfig existingEntity) {
    return Set.of(PropertyAlwaysUpdatable.class);
  }
}
