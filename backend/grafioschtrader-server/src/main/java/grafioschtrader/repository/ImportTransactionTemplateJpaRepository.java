package grafioschtrader.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import grafiosch.rest.UpdateCreateJpaRepository;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platformimport.csv.TemplateIdPurposeCsv;

public interface ImportTransactionTemplateJpaRepository extends JpaRepository<ImportTransactionTemplate, Integer>,
    ImportTransactionTemplateJpaRepositoryCustom, UpdateCreateJpaRepository<ImportTransactionTemplate> {

  Optional<ImportTransactionTemplate> findByIdTransactionImportPlatformAndTemplateCategoryAndTemplateFormatTypeAndValidSinceAndTemplateLanguage(
      Integer idTransactionImportPlatform, byte templateCategory, byte templateFormatType, LocalDate validSince,
      String templateLanguage);

  List<ImportTransactionTemplate> findByIdTransactionImportPlatformOrderByTemplatePurpose(
      Integer idTransactionImportPlatform);

  List<ImportTransactionTemplate> findByIdTransactionImportPlatformAndTemplateFormatTypeOrderByTemplatePurpose(
      Integer idTransactionImportPlatform, byte templateFormatType);

  /**
   * Reads the stored template group of a template without loading the template itself.
   *
   * @param idTransactionImportTemplate the ID of the template
   * @return the ID of its template group, or empty when the template does not exist
   */
  @Query("SELECT t.idTransactionImportPlatform FROM ImportTransactionTemplate t WHERE t.idTransactionImportTemplate = ?1")
  Optional<Integer> findIdPlatformByIdTemplate(Integer idTransactionImportTemplate);

  /**
   * Fetches template import metadata (template ID, purpose and parsed templateId) for all CSV-format templates of the
   * specified import platform.
   *
   * @param idTransactionImportPlatform the ID of the import‐transaction platform
   * @return a list of {@link TemplateIdPurposeCsv} projections
   */
  @Query(nativeQuery = true)
  List<TemplateIdPurposeCsv> getTemplateIdPurposeCsv(Integer idTransactionImportPlatform);

  /**
   * Retrieves all distinct import templates linked to the given import transaction header and its positions. ID of
   * Tenant is for security reason.
   *
   * @param idTransactionHead the ID of the transaction‐position header
   * @param idTenant          the tenant ID
   * @return a list of matching {@link ImportTransactionTemplate} entities
   */
  @Query(nativeQuery = true)
  List<ImportTransactionTemplate> getImportTemplateByImportTransPos(Integer idTransactionHead, Integer idTenant);
}
