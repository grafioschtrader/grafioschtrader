package grafiosch.repository;

import java.lang.annotation.Annotation;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;

import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.entities.GNetConfigEntity;

/**
 * Implementation of GNetConfigEntityJpaRepositoryCustom. Handles selective attribute updates for GNetConfigEntity,
 * allowing only useDetailLog and consumerUsage fields to be modified (marked with @PropertyAlwaysUpdatable).
 */
public class GNetConfigEntityJpaRepositoryImpl extends BaseRepositoryImpl<GNetConfigEntity>
    implements GNetConfigEntityJpaRepositoryCustom {

  @Autowired
  private GNetConfigEntityJpaRepository gnetConfigEntityJpaRepository;

  @Override
  public GNetConfigEntity saveOnlyAttributes(GNetConfigEntity newEntity, GNetConfigEntity existingEntity,
      Set<Class<? extends Annotation>> updatePropertyLevelClasses) throws Exception {
    return RepositoryHelper.saveOnlyAttributes(gnetConfigEntityJpaRepository, newEntity, existingEntity,
        updatePropertyLevelClasses);
  }

  @Override
  public Set<Class<? extends Annotation>> getUpdatePropertyLevels(GNetConfigEntity existingEntity) {
    // Only allow updating fields marked with @PropertyAlwaysUpdatable
    // This restricts updates to useDetailLog and consumerUsage only
    return Set.of(PropertyAlwaysUpdatable.class);
  }
}
