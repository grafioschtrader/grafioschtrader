package grafiosch.exportdelete;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import grafiosch.entities.EntityLimit;
import grafiosch.entities.Globalparameters;
import grafiosch.entities.MailSendRecv;
import grafiosch.entities.MailSettingForward;
import grafiosch.entities.MultilanguageString;
import grafiosch.entities.OAuthAuthorization;
import grafiosch.entities.ProposeChangeEntity;
import grafiosch.entities.ProposeChangeField;
import grafiosch.entities.ProposeRequest;
import grafiosch.entities.ProposeUserTask;
import grafiosch.entities.ReleaseNote;
import grafiosch.entities.Role;
import grafiosch.entities.TenantBase;
import grafiosch.entities.UDFData;
import grafiosch.entities.UDFDataShared;
import grafiosch.entities.UDFMetadata;
import grafiosch.entities.UDFMetadataGeneral;
import grafiosch.entities.UDFMetadataSubscription;
import grafiosch.entities.UDFSpecialTypeDisableUser;
import grafiosch.entities.User;
import grafiosch.entities.UserAccessToken;
import grafiosch.entities.UserDashboard;
import grafiosch.entities.UserEntityChangeCount;
import grafiosch.entities.UserPasskey;
import grafiosch.entities.UserPasswordReset;
import grafiosch.entities.UserRecoveryCode;
import grafiosch.entities.UserTotp;
import grafiosch.entities.WebPushSubscription;
import grafiosch.exportdelete.ExportDefinition.TENANT_USER;

/**
 * Helper class for export and delete operations. It provides utility methods to generate SQL queries and manage
 * {@link ExportDefinition}s. This class contains a predefined list of export definitions for various entities.
 */
public abstract class ExportDeleteHelper {

  private static final String SELECT_STR = "SELECT";
  private static final String DELETE_STR = "DELETE";
  public static final String UPDATE_STR = "UPDATE";

  private static String PROPOSE_USER_TASK_SEL = String.format(
      "t.* FROM %s t JOIN %s r ON t.id_propose_request = r.id_propose_request WHERE r.created_by = ?",
      ProposeUserTask.TABNAME, ProposeRequest.TABNAME);
  private static String PROPOSE_CHANGE_ENTITY_SEL = String.format(
      "e.* FROM %s e JOIN %s r ON e.id_propose_request = r.id_propose_request WHERE r.created_by = ?",
      ProposeChangeEntity.TABNAME, ProposeRequest.TABNAME);
  private static String PROPOSE_CHANGE_FIELD_SELDEL = String.format(
      "f.* FROM %s f INNER JOIN %s r ON f.id_propose_request = r.id_propose_request WHERE r.created_by = ?",
      ProposeChangeField.TABNAME, ProposeRequest.TABNAME);
  // Requests about the user that the user did not author: an unlock request is filed during login, before the security
  // context exists, so its created_by is 0 and the CREATED_BY definitions miss it. The RESTRICT key on id_target_user
  // would abort the deletion. Deleting the request row cascades to the task and its fields.
  private static String PROPOSE_REQUEST_TARGET_USER_DEL = String.format(
      "r.* FROM %s r JOIN %s t ON r.id_propose_request = t.id_propose_request WHERE t.id_target_user = ?",
      ProposeRequest.TABNAME, ProposeUserTask.TABNAME);
  // Another administrator may forward a message type to the deleted user. Without a redirect the message goes to the
  // main administrator again, so the setting of the other user is kept and only its target is cleared.
  private static String MAIL_SETTING_FORWARD_NULL_REDIRECT = String
      .format("UPDATE %s SET id_user_redirect = NULL WHERE id_user_redirect = ?", MailSettingForward.TABNAME);
  // Every internal message is stored twice, as the sender's copy ('S') and the receiver's copy ('R'). Only the deleted
  // user's own copies go, so the other party keeps the conversation, just as when users delete a message themselves. A
  // role
  // thread is shared by all members of the role: there only the user's own root row goes, which nobody else sees; the
  // rest stays until MailRoleMessagePurgeTask removes the thread. The IDs are captured before the deletion, because the
  // role marker of a thread may sit on a row that is itself deleted.
  private static String MAIL_SEND_RECV_OWN_COPY_SEL = String.format(
      "SELECT m.id_mail_send_recv FROM %s m WHERE (m.id_user_from = ? AND m.send_recv = 'S' OR m.id_user_to = ? "
          + "AND m.send_recv = 'R') AND (m.id_reply_to_local IS NULL OR NOT EXISTS (SELECT 1 FROM %s r "
          + "WHERE r.id_reply_to_local = m.id_reply_to_local AND r.id_role_to IS NOT NULL))",
      MailSendRecv.TABNAME, MailSendRecv.TABNAME);
  private static String MAIL_SEND_RECV_DEL = String.format("FROM %s WHERE id_mail_send_recv = ?", MailSendRecv.TABNAME);
  private static String USER_EXPORT = String.format(" * FROM %s WHERE id_tenant = ? OR id_user = 0", User.TABNAME);
  private static String UDF_METADATA_GENERAL_SELDEL = String.format(
      " umg.* FROM %s umg JOIN %s m ON umg.id_udf_metadata = m.id_udf_metadata WHERE m.id_user = ? AND NOT EXISTS (SELECT 1 FROM udf_metadata_subscription s WHERE s.id_udf_metadata = m.id_udf_metadata)",
      UDFMetadataGeneral.TABNAME, UDFMetadata.TABNAME);
  private static String UDF_METADATA_EXPORT = " m.* FROM udf_metadata m WHERE m.id_user = ? OR m.id_user = 0 UNION ALL SELECT m.id_udf_metadata, s.id_user, m.udf_special_type, m.description, m.description_help, m.udf_data_type, m.field_size, s.ui_order, m.share_mode FROM udf_metadata m JOIN udf_metadata_subscription s ON s.id_udf_metadata = m.id_udf_metadata WHERE s.id_user = ?";
  private static String UDF_SHARED_EXPORT = " d.* FROM udf_data_shared d JOIN udf_metadata m ON m.id_udf_metadata = d.id_udf_metadata WHERE m.id_user = ? OR EXISTS (SELECT 1 FROM udf_metadata_subscription s WHERE s.id_udf_metadata = m.id_udf_metadata AND s.id_user = ? )";
  private static String UDF_METADATA_GENERAL_EXPORT = String.format(
      " umg.* FROM %s umg JOIN %s m ON umg.id_udf_metadata = m.id_udf_metadata WHERE m.id_user = ? OR m.id_user = 0 OR EXISTS (SELECT 1 FROM udf_metadata_subscription s WHERE s.id_udf_metadata = m.id_udf_metadata AND s.id_user = ? )",
      UDFMetadataGeneral.TABNAME, UDFMetadata.TABNAME);
  private static String UDF_DATA_EXPORT = String.format(" * FROM %s WHERE id_user = ? OR id_user = 0", UDFData.TABNAME);

  public static ExportDefinition[] exportDefinitions = new ExportDefinition[] {
      // Export -> it runs with the first element
      // Delete it runs backwards
      new ExportDefinition("flyway_schema_history", TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(Globalparameters.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(MultilanguageString.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(MultilanguageString.MULTILINGUESTRINGS, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(TenantBase.TABNAME, TENANT_USER.ID_TENANT, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(User.TABNAME, TENANT_USER.ID_TENANT, USER_EXPORT, ExportDefinition.EXPORT_USE),
      new ExportDefinition(User.TABNAME, TENANT_USER.ID_TENANT, null, ExportDefinition.DELETE_USE),
      new ExportDefinition(UserDashboard.TABNAME, TENANT_USER.ID_USER, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(Role.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(ReleaseNote.TABNAME, TENANT_USER.NONE, null, ExportDefinition.EXPORT_USE),
      new ExportDefinition(User.TABNAME_USER_ROLE, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      new ExportDefinition(ProposeRequest.TABNAME, TENANT_USER.CREATED_BY, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(ProposeUserTask.TABNAME, TENANT_USER.CREATED_BY, PROPOSE_USER_TASK_SEL,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(ProposeChangeEntity.TABNAME, TENANT_USER.CREATED_BY, PROPOSE_CHANGE_ENTITY_SEL,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(ProposeChangeField.TABNAME, TENANT_USER.CREATED_BY, PROPOSE_CHANGE_FIELD_SELDEL,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      new ExportDefinition(ProposeRequest.TABNAME, TENANT_USER.ID_USER, PROPOSE_REQUEST_TARGET_USER_DEL,
          ExportDefinition.DELETE_USE),
      new ExportDefinition(EntityLimit.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      new ExportDefinition(UserEntityChangeCount.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      // UDF EXPORT: include global (id_user=0) data alongside user data
      new ExportDefinition(UDFMetadata.TABNAME, TENANT_USER.ID_USER, UDF_METADATA_EXPORT, ExportDefinition.EXPORT_USE),
      new ExportDefinition(UDFMetadataGeneral.TABNAME, TENANT_USER.ID_USER, UDF_METADATA_GENERAL_EXPORT,
          ExportDefinition.EXPORT_USE),
      new ExportDefinition(UDFData.TABNAME, TENANT_USER.ID_USER, UDF_DATA_EXPORT, ExportDefinition.EXPORT_USE),
      new ExportDefinition(UDFDataShared.TABNAME, TENANT_USER.ID_USER, UDF_SHARED_EXPORT, ExportDefinition.EXPORT_USE),
      new ExportDefinition(UDFSpecialTypeDisableUser.TABNAME, TENANT_USER.ID_USER, null,
          ExportDefinition.EXPORT_USE | ExportDefinition.DELETE_USE),
      // UDF DELETE: only user's own data (id_user=0 is preserved)
      new ExportDefinition(UDFData.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      new ExportDefinition(UDFMetadataGeneral.TABNAME, TENANT_USER.ID_USER, UDF_METADATA_GENERAL_SELDEL,
          ExportDefinition.DELETE_USE),
      new ExportDefinition(UDFMetadata.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      new ExportDefinition(UDFMetadata.TABNAME, TENANT_USER.ID_USER,
          "UPDATE udf_metadata SET id_user = NULL WHERE id_user = ? AND EXISTS (SELECT 1 FROM udf_metadata_subscription s WHERE s.id_udf_metadata = udf_metadata.id_udf_metadata)",
          ExportDefinition.DELETE_USE),
      new ExportDefinition(UDFMetadata.TABNAME, TENANT_USER.NONE,
          "FROM udf_metadata WHERE id_user IS NULL AND NOT EXISTS (SELECT 1 FROM udf_metadata_subscription s WHERE s.id_udf_metadata = udf_metadata.id_udf_metadata)",
          ExportDefinition.DELETE_USE),
      new ExportDefinition(UDFMetadataSubscription.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      // Messages are never exported, they belong to two users at once
      new ExportDefinition(MailSendRecv.TABNAME, TENANT_USER.ID_USER, MAIL_SEND_RECV_DEL, ExportDefinition.DELETE_USE,
          MAIL_SEND_RECV_OWN_COPY_SEL),
      new ExportDefinition(MailSettingForward.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      new ExportDefinition(MailSettingForward.TABNAME, TENANT_USER.ID_USER, MAIL_SETTING_FORWARD_NULL_REDIRECT,
          ExportDefinition.DELETE_USE),
      // Only hashes of access tokens are stored, which are worthless on another instance: delete, never export. The
      // OAuth families stand before their tokens, so the backward deletion removes the tokens first.
      new ExportDefinition(OAuthAuthorization.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      new ExportDefinition(UserAccessToken.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      new ExportDefinition(UserPasswordReset.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      // Sign-in methods have no value in another database, and a secret does not belong in a download
      new ExportDefinition(UserTotp.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      new ExportDefinition(UserRecoveryCode.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      new ExportDefinition(UserPasskey.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE),
      // A push subscription is bound to one browser installation and to the key pair of this instance
      new ExportDefinition(WebPushSubscription.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE), };

  /**
   * Adds additional {@link ExportDefinition}s to the existing list.
   *
   * @param addED An array of {@link ExportDefinition}s to add.
   */
  public static void addExportDefinitions(ExportDefinition[] addED) {
    // Multiple application contexts in the same JVM register the same static definitions. Replay each only once.
    exportDefinitions = Stream.concat(Arrays.stream(exportDefinitions), Arrays.stream(addED)).distinct()
        .toArray(ExportDefinition[]::new);
  }

  /**
   * Generates an SQL query (SELECT or DELETE) based on the provided {@link ExportDefinition}.
   *
   * @param exportDefinition The definition to use for query generation.
   * @param exportOrDelete   A flag indicating whether to generate an EXPORT (SELECT) or DELETE query (e.g.,
   *                         {@link ExportDefinition#EXPORT_USE} or {@link ExportDefinition#DELETE_USE}).
   * @param user             The user context for whom the query is being generated (used for tenant/user ID filtering).
   * @return The generated SQL query string.
   */
  static String getQuery(ExportDefinition exportDefinition, int exportOrDelete, User user) {
    String query = exportDefinition.sqlStatement;
    if (exportDefinition.tenantUser == TENANT_USER.ID_USER_DIFFERENT) {
      return query;
    } else if (query == null) {
      switch (exportDefinition.tenantUser) {
      case ID_TENANT:
        query = String.format("FROM %s WHERE id_tenant = %d", exportDefinition.table, user.getIdTenant());
        break;
      case ID_USER:
        query = String.format("FROM %s WHERE id_user = %d", exportDefinition.table, user.getIdUser());
        break;
      case CREATED_BY:
        query = String.format("FROM %s WHERE created_by = %d", exportDefinition.table, user.getIdUser());
        break;
      default:
        query = String.format("FROM %s", exportDefinition.table);
      }

      if ((exportOrDelete & ExportDefinition.EXPORT_USE) == ExportDefinition.EXPORT_USE) {
        query = " * " + query;
      }
    }
    if (query.startsWith(UPDATE_STR + " ")) {
      return query;
    } else {
      return ((exportOrDelete & ExportDefinition.EXPORT_USE) == ExportDefinition.EXPORT_USE ? SELECT_STR : DELETE_STR)
          + " " + query;
    }
  }

  /**
   * Counts the number of '?' placeholders in an SQL query string and creates an array of parameters (User ID or Tenant
   * ID) to substitute them. This is typically used for prepared statements.
   *
   * @param exportDefinition The {@link ExportDefinition} related to the query.
   * @param query            The SQL query string containing '?' placeholders.
   * @param user             The user context, used to get the appropriate ID (User or Tenant).
   * @return An array of Objects (Integers) containing the IDs to be used as parameters for the query.
   */
  static Object[] getParamArrayOfStatementForIdTenantOrIdUser(ExportDefinition exportDefinition, String query,
      User user) {
    int countIdTenant = 0;
    Matcher matcher = Pattern.compile("=\\s*\\?(\\s|$)").matcher(query);
    while (matcher.find()) {
      countIdTenant++;
    }
    Object[] idTenatArray = new Integer[countIdTenant];
    Arrays.fill(idTenatArray,
        exportDefinition.tenantUser == TENANT_USER.ID_USER || exportDefinition.tenantUser == TENANT_USER.CREATED_BY
            ? user.getIdUser()
            : user.getIdTenant());
    return idTenatArray;
  }

}
