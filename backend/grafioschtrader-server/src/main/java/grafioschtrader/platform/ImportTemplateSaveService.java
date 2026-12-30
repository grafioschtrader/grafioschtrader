package grafioschtrader.platform;

import java.lang.annotation.Annotation;
import java.util.Optional;
import java.util.Set;

import org.apache.commons.lang3.SerializationUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertySelectiveUpdatableOrWhenNull;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.ResourceNotFoundException;
import grafiosch.service.DailyLimitService;
import grafiosch.service.EntityLimitService;
import grafiosch.service.ProposeChangeService;
import grafiosch.types.OperationType;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.entities.ImportTransactionPlatform;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.repository.ImportTransactionPlatformJpaRepository;
import grafioschtrader.repository.ImportTransactionTemplateJpaRepository;

/**
 * Saves complete import templates that do not come from the edit dialog, that is from an uploaded file or from an AI
 * assistant. The rights are those of the dialog: who may edit the template group saves directly, for everybody else a
 * data change request is saved.
 *
 * <p>
 * Everything that is written consumes one unit of the daily {@code ImportTransactionTemplate} budget, exactly as in the
 * dialog. What changes nothing costs nothing, not even with an exhausted budget. The template group is locked before
 * anything is compared, so that the same template sent twice at the same time is saved or requested only once.
 * </p>
 */
@Service
public class ImportTemplateSaveService {

  private static final String ENTITY_NAME = ImportTransactionTemplate.class.getSimpleName();

  /** Property holding the template group, which carries the rights on a template. */
  private static final String PARENT_PROPERTY = "idTransactionImportPlatform";

  private static final Set<Class<? extends Annotation>> UPDATE_LEVELS = Set
      .of(PropertySelectiveUpdatableOrWhenNull.class, PropertyAlwaysUpdatable.class);

  private final ImportTransactionPlatformJpaRepository platforms;
  private final ImportTransactionTemplateJpaRepository templates;
  private final ProposeChangeService proposeChangeService;
  private final DailyLimitService dailyLimits;
  private final EntityLimitService entityLimits;

  public ImportTemplateSaveService(ImportTransactionPlatformJpaRepository platforms,
      ImportTransactionTemplateJpaRepository templates, ProposeChangeService proposeChangeService,
      DailyLimitService dailyLimits, EntityLimitService entityLimits) {
    this.platforms = platforms;
    this.templates = templates;
    this.proposeChangeService = proposeChangeService;
    this.dailyLimits = dailyLimits;
    this.entityLimits = entityLimits;
  }

  /** What became of a template. */
  public enum Outcome {
    CREATED, UPDATED,
    /** A request for a new template was saved, the template itself does not exist yet. */
    PROPOSED_NEW,
    /** A request to change a template was saved, the stored template is still the old one. */
    PROPOSED_CHANGE,
    /** The stored template already has this content. */
    UNCHANGED_STORED,
    /** The user already has an open request with this content. */
    UNCHANGED_REQUESTED
  }

  /**
   * The result of saving.
   *
   * @param template the stored template, null when there is none yet
   */
  public record SaveResult(Outcome outcome, ImportTransactionTemplate template) {
  }

  /** The user already has as many templates as allowed. Each caller reports it in its own way. */
  public static class TooManyTemplatesException extends RuntimeException {
    private static final long serialVersionUID = 1L;
  }

  /**
   * Saves a template and replaces the one with the same key, as an upload does.
   *
   * @param template the template with all metadata and the id of its group
   * @param reason   the reason of a data change request
   * @param user     the user of the security context
   * @throws DataViolationException                               when the template breaks a rule
   * @throws TooManyTemplatesException                            when the user may not have another template
   * @throws grafiosch.exceptions.LimitEntityTransactionException when the changes of the day are used up
   */
  @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
  public SaveResult createOrReplace(ImportTransactionTemplate template, String reason, User user) throws Exception {
    ImportTransactionPlatform platform = lockPlatform(template.getIdTransactionImportPlatform());
    Optional<ImportTransactionTemplate> stored = templates.findByKeyOf(template);
    return stored.isPresent() ? replace(stored.get(), template, platform, reason, user)
        : save(template, null, platform, reason, user);
  }

  /**
   * Saves a new template and never replaces one.
   *
   * @throws DataViolationException also when another template with the same key has a different content
   * @see #createOrReplace(ImportTransactionTemplate, String, User)
   */
  @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
  public SaveResult create(ImportTransactionTemplate template, String reason, User user) throws Exception {
    ImportTransactionPlatform platform = lockPlatform(template.getIdTransactionImportPlatform());
    Optional<ImportTransactionTemplate> stored = templates.findByKeyOf(template);
    // With a different content the validation refuses the used key
    return stored.isPresent() && template.hasSameContent(stored.get())
        ? new SaveResult(Outcome.UNCHANGED_STORED, stored.get())
        : save(template, null, platform, reason, user);
  }

  /**
   * Changes a stored template, including its key.
   *
   * @param idTemplate the stored template, which also determines the group and thus the rights
   * @param version    version of the template the change is based on
   * @param changed    the template with the new values
   * @throws DataViolationException also when the template was changed since that version
   * @see #createOrReplace(ImportTransactionTemplate, String, User)
   */
  @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
  public SaveResult update(Integer idTemplate, Integer version, ImportTransactionTemplate changed, String reason,
      User user) throws Exception {
    ImportTransactionPlatform platform = lockPlatform(
        templates.findIdPlatformByIdTemplate(idTemplate).orElseThrow(() -> new ResourceNotFoundException(idTemplate)));
    ImportTransactionTemplate stored = templates.findById(idTemplate)
        .orElseThrow(() -> new ResourceNotFoundException(idTemplate));
    if (!stored.getVersion().equals(version)) {
      throw changedMeanwhile();
    }
    try {
      return replace(stored, changed, platform, reason, user);
    } catch (OptimisticLockingFailureException e) {
      // The dialog saves without the lock on the group
      throw changedMeanwhile();
    }
  }

  private SaveResult replace(ImportTransactionTemplate stored, ImportTransactionTemplate changed,
      ImportTransactionPlatform platform, String reason, User user) throws Exception {
    if (changed.hasSameKey(stored) && changed.hasSameContent(stored)) {
      return new SaveResult(Outcome.UNCHANGED_STORED, stored);
    }
    // The stored template stays as it is, because a request consists of the differences to it
    ImportTransactionTemplate copy = SerializationUtils.clone(stored);
    DataHelper.updateEntityWithUpdatable(changed, copy, UPDATE_LEVELS);
    return save(copy, stored, platform, reason, user);
  }

  /** @param stored the template as it is stored, null for a new one */
  private SaveResult save(ImportTransactionTemplate template, ImportTransactionTemplate stored,
      ImportTransactionPlatform platform, String reason, User user) throws Exception {
    boolean savesDirectly = UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, platform);
    if (!savesDirectly && isAlreadyProposed(template, stored, platform, user)) {
      return new SaveResult(Outcome.UNCHANGED_REQUESTED, stored);
    }
    dailyLimits.check(user, ENTITY_NAME, 1);
    SaveResult result = savesDirectly ? store(template, stored, user) : propose(template, stored, platform, reason);
    dailyLimits.log(user.getIdUser(), ENTITY_NAME, stored == null ? OperationType.ADD : OperationType.UPDATE, 1);
    return result;
  }

  private boolean isAlreadyProposed(ImportTransactionTemplate template, ImportTransactionTemplate stored,
      ImportTransactionPlatform platform, User user) throws Exception {
    return stored == null
        ? proposeChangeService.isNewEntityAlreadyProposed(user.getIdUser(), template, platform, PARENT_PROPERTY)
        : proposeChangeService.isChangeAlreadyProposed(user.getIdUser(), template, stored, UPDATE_LEVELS);
  }

  private SaveResult store(ImportTransactionTemplate template, ImportTransactionTemplate stored, User user)
      throws Exception {
    // A new template is added outside the generic create, so the lifetime cap is checked here; an update adds none
    if (stored == null
        && !entityLimits.fitsWithinLimit(user, LimitKeyConfig.KEY_IMPORT_TRANSACTION_TEMPLATE, null, 1)) {
      throw new TooManyTemplatesException();
    }
    return new SaveResult(stored == null ? Outcome.CREATED : Outcome.UPDATED,
        templates.saveOnlyAttributes(template, stored, UPDATE_LEVELS));
  }

  private SaveResult propose(ImportTransactionTemplate template, ImportTransactionTemplate stored,
      ImportTransactionPlatform platform, String reason) throws Exception {
    templates.validateTemplate(template);
    String note = StringUtils.left(reason, BaseConstants.FID_MAX_LETTERS);
    if (stored == null) {
      proposeChangeService.proposeNewEntity(template, platform, PARENT_PROPERTY, note);
      return new SaveResult(Outcome.PROPOSED_NEW, null);
    }
    proposeChangeService.proposeChange(template, stored, platform, UPDATE_LEVELS, note);
    return new SaveResult(Outcome.PROPOSED_CHANGE, stored);
  }

  private ImportTransactionPlatform lockPlatform(Integer idPlatform) {
    return platforms.findByIdAndLock(idPlatform).orElseThrow(() -> new ResourceNotFoundException(idPlatform));
  }

  private static DataViolationException changedMeanwhile() {
    return new DataViolationException("PDF_TEMPLATE_AS_TXT", "gt.imptemplate.version.changed", new Object[0]);
  }
}
