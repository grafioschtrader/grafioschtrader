package grafioschtrader.repository;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;

import grafiosch.repository.BaseRepositoryImpl;
import grafioschtrader.entities.ImportTransactionPlatform;
import grafioschtrader.platform.IPlatformTransactionImport;

public class ImportTransactionPlatformJpaRepositoryImpl extends BaseRepositoryImpl<ImportTransactionPlatform>
    implements ImportTransactionPlatformJpaRepositoryCustom {

  @Autowired
  private ImportTransactionPlatformJpaRepository importTransactionPlatformJpaRepository;

  @Autowired(required = false)
  public List<IPlatformTransactionImport> platformTransactionImportList = new ArrayList<>();

  @Override
  public ImportTransactionPlatform saveOnlyAttributes(ImportTransactionPlatform importTransactionPlatform,
      ImportTransactionPlatform existingEntity, final Set<Class<? extends Annotation>> updatePropertyLevelClasses) {
    if (existingEntity != null) {
      // The creator is the source of the rights on the group and its templates, so it never comes from the client
      importTransactionPlatform.setCreatedBy(existingEntity.getCreatedBy());
      importTransactionPlatform.setCreationTime(existingEntity.getCreationTime());
    }
    return importTransactionPlatformJpaRepository.save(importTransactionPlatform);
  }

  @Override
  public List<IPlatformTransactionImport> getPlatformTransactionImport() {
    return this.platformTransactionImportList;
  }

}
