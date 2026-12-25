package grafiosch.exportdelete;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import grafiosch.BaseConstants;
import grafiosch.entities.EntityLimit;
import grafiosch.entities.TenantAccess;
import grafiosch.entities.TenantBase;
import grafiosch.entities.User;
import grafiosch.exportdelete.ExportDefinition.TENANT_USER;

/**
 * Deletes the private data of the main tenant of a user in the application context. This class iterates through
 * {@link ExportDefinition}s to perform delete operations and optionally update 'created_by' fields to a system user.
 * The {@link DeleteScope} decides which of the definitions run.
 */
public class MySqlDeleteMyData {

  /** Tables whose rows keep a {@link DeleteScope#TENANT_DATA} account usable. */
  private static final Set<String> KEPT_BY_TENANT_DATA = Set.of(TenantBase.TABNAME, User.TABNAME,
      User.TABNAME_USER_ROLE, EntityLimit.TABNAME);

  /**
   * Tables the cascade complement of {@link DeleteScope#TENANT_DATA} never empties: the kept rows above and the grants,
   * which the caller clears on its own because they also reference other users and tenants.
   */
  private static final Set<String> SKIPPED_BY_CASCADE_COMPLEMENT = Set.of(TenantBase.TABNAME, User.TABNAME,
      User.TABNAME_USER_ROLE, EntityLimit.TABNAME, TenantAccess.TABNAME);

  /** Foreign keys of the current schema that cascade the deletion of a tenant or a user row. */
  private static final String CASCADING_KEYS = """
      SELECT DISTINCT k.TABLE_NAME, k.COLUMN_NAME, k.REFERENCED_TABLE_NAME
      FROM information_schema.REFERENTIAL_CONSTRAINTS r
      JOIN information_schema.KEY_COLUMN_USAGE k ON k.CONSTRAINT_SCHEMA = r.CONSTRAINT_SCHEMA
      AND k.CONSTRAINT_NAME = r.CONSTRAINT_NAME AND k.TABLE_NAME = r.TABLE_NAME
      WHERE r.CONSTRAINT_SCHEMA = DATABASE() AND r.REFERENCED_TABLE_NAME IN ('tenant', 'user')
      AND r.DELETE_RULE = 'CASCADE' ORDER BY k.TABLE_NAME, k.COLUMN_NAME""";

  private JdbcTemplate jdbcTemplate;
  private User user;
  private final DeleteScope scope;
  private final Logger log = LoggerFactory.getLogger(this.getClass());

  /**
   * Constructs a MySqlDeleteMyData instance that deletes the whole account.
   *
   * @param jdbcTemplate The Spring JDBC template.
   * @param user         The user whose data will be deleted.
   */
  public MySqlDeleteMyData(JdbcTemplate jdbcTemplate, User user) {
    this(jdbcTemplate, user, DeleteScope.ACCOUNT);
  }

  /**
   * Constructs a MySqlDeleteMyData instance for the given extent.
   *
   * @param jdbcTemplate The Spring JDBC template.
   * @param user         The user whose data will be deleted; its tenant is the tenant whose data is deleted.
   * @param scope        Which definitions run, see {@link DeleteScope}.
   */
  public MySqlDeleteMyData(JdbcTemplate jdbcTemplate, User user, DeleteScope scope) {
    this.jdbcTemplate = jdbcTemplate;
    this.user = user;
    this.scope = scope;
  }

  /**
   * Executes the data deletion process. It iterates through the definitions of the scope in reverse order. For each
   * definition, if it's marked for deletion ({@link ExportDefinition#isDelete()}) or for changing user ID
   * ({@link ExportDefinition#isChangeUserId()}), it prepares and executes an update/delete query. Afterwards, it
   * performs a second pass to change 'created_by' fields for definitions marked with
   * {@link ExportDefinition#isChangeUserIdForCreatedBy()}. For {@link DeleteScope#TENANT_DATA} a third pass empties the
   * tables that an account deletion leaves to the cascades of the tenant and user rows.
   */
  public void deleteMyData() {
    ExportDefinition[] deleteDefinitions = definitionsOfScope(false);
    CapturedDeleteRows capturedRows = new CapturedDeleteRows(jdbcTemplate, deleteDefinitions, user);
    for (int i = deleteDefinitions.length - 1; i >= 0; i--) {
      ExportDefinition exportDefinition = deleteDefinitions[i];
      if (exportDefinition.isDelete()) {
        if (!capturedRows.delete(exportDefinition)) {
          prepareAndExecuteUpdateQuery(exportDefinition);
        }
      } else if (exportDefinition.isChangeUserId()) {
        prepareAndExecuteUpdateQuery(exportDefinition);
      }
    }

    // When successful delete then change created by of shared entities to system user
    ExportDefinition[] createdByDefinitions = definitionsOfScope(true);
    for (int i = createdByDefinitions.length - 1; i >= 0; i--) {
      ExportDefinition exportDefinition = createdByDefinitions[i];
      if (exportDefinition.isChangeUserIdForCreatedBy()) {
        String updateQuery = "update " + exportDefinition.table + " set created_by = " + BaseConstants.SYSTEM_ID_USER
            + " where created_by = " + user.getIdUser();
        jdbcTemplate.update(updateQuery);
      }
    }
    if (scope == DeleteScope.TENANT_DATA) {
      deleteCascadeComplement();
    }
  }

  /**
   * Filters the merged definitions by the scope, separately for the delete pass and for the {@code created_by} pass.
   * The capture of {@link CapturedDeleteRows} sees only the delete definitions, so a skipped definition is never
   * executed in any form. For {@link DeleteScope#USER} the two differ: a definition such as the private instruments of
   * a tenant carries both a tenant-scoped delete and the {@code created_by} flag, and only the latter applies to a
   * viewer.
   *
   * @param createdByPass true for the definitions of the {@code created_by} pass
   */
  private ExportDefinition[] definitionsOfScope(boolean createdByPass) {
    return switch (scope) {
    case ACCOUNT -> ExportDeleteHelper.exportDefinitions;
    case TENANT_DATA -> Arrays.stream(ExportDeleteHelper.exportDefinitions)
        .filter(d -> !KEPT_BY_TENANT_DATA.contains(d.table)).toArray(ExportDefinition[]::new);
    case USER -> Arrays.stream(ExportDeleteHelper.exportDefinitions)
        .filter(d -> createdByPass ? d.isChangeUserIdForCreatedBy() : isUserDeleteDefinition(d))
        .toArray(ExportDefinition[]::new);
    };
  }

  /**
   * A delete definition of the {@link DeleteScope#USER} scope addresses the user by its id and never the tenant, and it
   * is not the definition of the user table itself, whose row the caller deletes.
   */
  private static boolean isUserDeleteDefinition(ExportDefinition definition) {
    boolean byUser = definition.tenantUser == TENANT_USER.ID_USER
        || definition.tenantUser == TENANT_USER.ID_USER_DIFFERENT || definition.tenantUser == TENANT_USER.CREATED_BY;
    return byUser && definition.isDelete() && !User.TABNAME.equals(definition.table);
  }

  /**
   * Empties every table whose foreign key to {@code tenant} or {@code user} cascades, for the tenant and the user of
   * this deletion. An account deletion relies on these cascades; {@link DeleteScope#TENANT_DATA} keeps the referenced
   * rows, so the cascades never fire. Children of the deleted rows follow by their own cascades.
   */
  private void deleteCascadeComplement() {
    List<String[]> keys = jdbcTemplate.query(CASCADING_KEYS,
        (rs, _) -> new String[] { rs.getString(1), rs.getString(2), rs.getString(3) });
    for (String[] key : keys) {
      if (SKIPPED_BY_CASCADE_COMPLEMENT.contains(key[0])) {
        continue;
      }
      Integer id = TenantBase.TABNAME.equals(key[2]) ? user.getIdTenant() : user.getIdUser();
      String query = "DELETE FROM " + key[0] + " WHERE " + key[1] + " = ?";
      int count = jdbcTemplate.update(query, id);
      if (count > 0) {
        log.debug("Execute: query={}, param={}, rows={}", query, id, count);
      }
    }
  }

  /**
   * Prepares and executes an update (DELETE or UPDATE) query based on an {@link ExportDefinition}.
   *
   * @param exportDefinition The definition guiding the query generation and execution.
   */
  private void prepareAndExecuteUpdateQuery(ExportDefinition exportDefinition) {
    String query = ExportDeleteHelper.getQuery(exportDefinition, ExportDefinition.DELETE_USE, user);
    Object[] idArray = ExportDeleteHelper.getParamArrayOfStatementForIdTenantOrIdUser(exportDefinition, query, user);
    log.debug("Execute: query={}, param={}", query, idArray);
    jdbcTemplate.update(query, idArray);
  }

}
