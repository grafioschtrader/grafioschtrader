package grafiosch.repository;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ResourceLoader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.BaseConstants;
import grafiosch.dto.AccountDeletionEligibility;
import grafiosch.dto.AccountDeletionEligibility.DeletionEligibility;
import grafiosch.entities.TenantAccess;
import grafiosch.entities.TenantBase;
import grafiosch.entities.User;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.exportdelete.AdditionalExportQuery;
import grafiosch.exportdelete.DeleteScope;
import grafiosch.exportdelete.IExportMyDataAddon;
import grafiosch.exportdelete.MySqlDeleteMyData;
import grafiosch.exportdelete.MySqlExportMyData;
import grafiosch.service.DemoAccountService;
import grafiosch.types.TenantAccessLevel;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Abstract base implementation for tenant-specific data operations. Provides concrete implementations for data deletion
 * and export functionality.
 *
 * @param <T> the entity type handled by this repository
 */
public abstract class TenantBaseImpl<T> extends BaseRepositoryImpl<T> implements TenantBaseCustom {

  private static final Logger log = LoggerFactory.getLogger(TenantBaseImpl.class);

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Autowired
  private DemoAccountService demoAccountService;

  @PersistenceContext
  private EntityManager entityManager;

  @Autowired
  private ResourceLoader resourceLoader;

  @Autowired
  private TenantAccessJpaRepository tenantAccessJpaRepository;

  @Autowired
  private UserJpaRepository userJpaRepository;

  /**
   * Optional application-specific contributors that add extra rows and/or plain-text documents to the export ZIP. May
   * be empty when no module provides one.
   */
  @Autowired(required = false)
  private List<IExportMyDataAddon> exportMyDataAddons;

  /**
   * {@inheritDoc}
   * <p>
   * Both deletion paths run under READ COMMITTED. Several delete statements filter shared tables by a column without an
   * index and therefore take a locking read on every row they scan. Under REPEATABLE READ, MariaDB 11.6+ snapshot
   * isolation rejects such a read with "Record has changed since last read" as soon as a background job (price or
   * corporate-action loading) commits a change to any scanned row after this transaction's snapshot, so the account
   * deletion would fail whenever such a job is running.
   */
  @Override
  @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
  public void deleteMyDataAndUserAccount() throws Exception {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    assertHomeTenant(user);
    demoAccountService.assertNotDemo(user);
    assertNoDependentClientsOrViewers(user);

    beforeDeleteTenantData(user.getActualIdTenant());
    MySqlDeleteMyData mySqlDeleteMyData = new MySqlDeleteMyData(jdbcTemplate, user);
    mySqlDeleteMyData.deleteMyData();
    afterDeleteTenantData();
  }

  /**
   * Refuses self-account-deletion while the user is still tied to other tenants, because the deletion only removes the
   * user's own home tenant and would otherwise orphan those relationships: managed client tenants would lose their only
   * MANAGE grant (cascade-deleted with the user) and become permanently read-only, and shared viewers would silently
   * lose access. The user must delete their clients and revoke all shared access first. Enforced on the backend so it
   * cannot be bypassed by a non-frontend caller.
   *
   * @param user the user requesting deletion of their own account
   * @throws GeneralNotTranslatedWithArgumentsException if the user still manages clients or still shares their
   *                                                    portfolio
   */
  private void assertNoDependentClientsOrViewers(User user) {
    switch (getAccountDeletionEligibility(user).getStatus()) {
    case HAS_CLIENTS -> throw new GeneralNotTranslatedWithArgumentsException("g.delete.account.has.clients", null);
    case HAS_VIEWERS -> throw new GeneralNotTranslatedWithArgumentsException("g.delete.account.has.viewers", null);
    default -> {
      // DELETABLE: nothing to do.
    }
    }
  }

  @Override
  public AccountDeletionEligibility getAccountDeletionEligibility(User user) {
    // (A) The user is an advisor: any MANAGE grant on another tenant is a managed client.
    boolean hasManagedClients = tenantAccessJpaRepository.findByIdUser(user.getIdUser()).stream()
        .anyMatch(ta -> ta.getAccessLevel() == TenantAccessLevel.MANAGE);
    if (hasManagedClients) {
      return new AccountDeletionEligibility(DeletionEligibility.HAS_CLIENTS);
    }
    // (B) Others can still read the user's own home tenant: read grants held by other users, or pure read-only viewer
    // logins co-resident on the home tenant.
    Integer homeTenant = user.getActualIdTenant();
    boolean sharedToOthers = tenantAccessJpaRepository.findByIdTenant(homeTenant).stream()
        .anyMatch(ta -> !ta.getIdUser().equals(user.getIdUser()));
    boolean hasViewerLogins = userJpaRepository.findByIdTenantAndHomeTenantReadOnlyTrue(homeTenant).stream()
        .anyMatch(v -> !v.getIdUser().equals(user.getIdUser()));
    if (sharedToOthers || hasViewerLogins) {
      return new AccountDeletionEligibility(DeletionEligibility.HAS_VIEWERS);
    }
    return new AccountDeletionEligibility(DeletionEligibility.DELETABLE);
  }

  /** Runs under READ COMMITTED for the reason given at {@link #deleteMyDataAndUserAccount()}. */
  @Override
  @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
  public void deleteManagedClientData(User clientUser) throws Exception {
    demoAccountService.assertNotDemo(clientUser);

    beforeDeleteTenantData(clientUser.getActualIdTenant());
    new MySqlDeleteMyData(jdbcTemplate, clientUser).deleteMyData();
    afterDeleteTenantData();
  }

  /**
   * {@inheritDoc}
   * <p>
   * A managed client tenant is deleted only when the demo account demonstrably created it: its {@code create_id_user}
   * is the demo user, it is no protected tenant, and its only user is a read-only client login. Any other tenant the
   * demo account manages keeps its data; only the grant goes, and the tenant is logged for clarification.
   */
  @Override
  @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
  public void resetDemoAccountRelations(User demo, Set<Integer> protectedTenants) throws Exception {
    assertDemoResetTarget(demo, protectedTenants);
    for (TenantAccess grant : tenantAccessJpaRepository.findByIdUser(demo.getIdUser())) {
      if (grant.getAccessLevel() == TenantAccessLevel.MANAGE) {
        deleteDemoClient(demo, grant.getIdTenant(), protectedTenants);
      }
    }
    tenantAccessJpaRepository.deleteByIdUserOrIdTenant(demo.getIdUser(), demo.getIdTenant());
    for (User viewer : userJpaRepository.findByIdTenantAndHomeTenantReadOnlyTrue(demo.getIdTenant())) {
      deleteViewerLogin(viewer);
    }
  }

  private void deleteDemoClient(User demo, Integer idClientTenant, Set<Integer> protectedTenants) throws Exception {
    List<Integer> creators = jdbcTemplate.queryForList(
        "SELECT create_id_user FROM " + TenantBase.TABNAME + " WHERE id_tenant = ?", Integer.class, idClientTenant);
    List<User> clientLogins = userJpaRepository.findByIdTenantAndHomeTenantReadOnlyTrue(idClientTenant);
    boolean createdByDemo = creators.size() == 1 && demo.getIdUser().equals(creators.getFirst());
    if (createdByDemo && !protectedTenants.contains(idClientTenant) && clientLogins.size() == 1
        && userJpaRepository.findByIdTenantAndHomeTenantReadOnlyFalse(idClientTenant).isEmpty()) {
      deleteManagedClientData(clientLogins.getFirst());
    } else {
      log.warn("Demo account {} manages tenant {} that it did not demonstrably create; only the grant is removed",
          demo.getIdUser(), idClientTenant);
    }
  }

  /**
   * {@inheritDoc}
   * <p>
   * The user-scoped definitions also clear the references other users hold on the viewer, such as a mail forwarding to
   * it, and hand rows it created to the system user, so the final delete of the user row cannot be blocked.
   */
  @Override
  @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
  public void deleteViewerLogin(User viewer) {
    if (!viewer.isHomeTenantReadOnly()) {
      throw new IllegalArgumentException("User " + viewer.getIdUser() + " is not a read-only viewer login");
    }
    new MySqlDeleteMyData(jdbcTemplate, viewer, DeleteScope.USER).deleteMyData();
    jdbcTemplate.update("DELETE FROM " + User.TABNAME + " WHERE id_user = ?", viewer.getIdUser());
  }

  /** Runs under READ COMMITTED for the reason given at {@link #deleteMyDataAndUserAccount()}. */
  @Override
  @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
  public void deleteDemoTenantData(User demo, Set<Integer> protectedTenants) throws Exception {
    assertDemoResetTarget(demo, protectedTenants);
    entityManager.flush();
    beforeDeleteTenantData(demo.getIdTenant());
    new MySqlDeleteMyData(jdbcTemplate, demo, DeleteScope.TENANT_DATA).deleteMyData();
    afterDeleteTenantData();
    // No entity still managed from before the JDBC deletions may be flushed over the copy that follows
    entityManager.flush();
    entityManager.clear();
  }

  /**
   * Guards every destructive demo reset method, so that it can never run on a real account: the user must be a demo
   * account and the sole writable owner of its home tenant, and that tenant must not be one of the protected source
   * tenants.
   *
   * @param demo             the freshly loaded demo user, whose {@code idTenant} is its home tenant
   * @param protectedTenants the tenants no reset may touch
   * @throws IllegalArgumentException before any statement when a condition fails
   */
  private void assertDemoResetTarget(User demo, Set<Integer> protectedTenants) {
    Integer idTenant = demo.getIdTenant();
    if (!demoAccountService.isDemo(demo) || demo.isHomeTenantReadOnly() || idTenant == null
        || protectedTenants.contains(idTenant)) {
      throw new IllegalArgumentException("User " + demo.getIdUser() + " is no resettable demo account");
    }
    List<User> writable = userJpaRepository.findByIdTenantAndHomeTenantReadOnlyFalse(idTenant);
    if (writable.size() != 1 || !writable.getFirst().getIdUser().equals(demo.getIdUser())) {
      throw new IllegalArgumentException("User " + demo.getIdUser() + " is not the sole owner of tenant " + idTenant);
    }
  }

  /**
   * Removes application-owned dependants before deleting a home tenant. Called after the deletion guards, within the
   * same transaction as the personal-data deletion; any exception rolls back both. The default host has no dependants.
   *
   * @param idTenant the home tenant being deleted, including the client's home tenant for managed-client deletion
   * @throws Exception if dependant cleanup fails
   */
  protected void beforeDeleteTenantData(Integer idTenant) throws Exception {
  }

  /** Releases shared application data that lost its last reference through the tenant's cascading deletes. */
  protected void afterDeleteTenantData() {
  }

  /**
   * Exports personal data for the currently authenticated user as a ZIP file. The ZIP file contains two SQL scripts:
   * <ol>
   * <li>A DDL (Data Definition Language) script (e.g., "gt_ddl.sql") for table structures.</li>
   * <li>A DML (Data Manipulation Language) script ("gt_data.sql") containing the user's personal data as INSERT
   * statements.</li>
   * </ol>
   * The method retrieves the user from the security context, generates the DML data using
   * MySqlExportMyData#exportDataMyData(), and then streams the DDL file and the generated DML data into a ZIP file
   * directly to the {@link HttpServletResponse}.
   *
   * @param response The {@link HttpServletResponse} to which the ZIP file will be written. The response headers will be
   *                 set for a file attachment named {@link BaseConstants#PERSONAL_DATA_ZIP_FILENAME}.
   * @throws Exception if any error occurs during data export, resource loading, ZIP stream creation, or writing to the
   *                   response stream. This can include {@link java.io.IOException} during stream operations or
   *                   exceptions from {@link MySqlExportMyData#exportDataMyData()}.
   */
  @Override
  public void getExportPersonalDataAsZip(HttpServletResponse response) throws Exception {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    assertHomeTenant(user);
    String ddlFileName = "gt_ddl.sql";

    List<IExportMyDataAddon> addons = exportMyDataAddons == null ? Collections.emptyList() : exportMyDataAddons;
    List<AdditionalExportQuery> additionalExportQueries = new ArrayList<>();
    Map<String, String> zipTextEntries = new LinkedHashMap<>();
    for (IExportMyDataAddon addon : addons) {
      additionalExportQueries.addAll(addon.getAdditionalExportQueries(user));
      zipTextEntries.putAll(addon.getZipTextEntries(user));
    }

    StringBuilder sqlStatement = new MySqlExportMyData(jdbcTemplate, user).exportDataMyData(additionalExportQueries);
    sqlStatement.append(restoreDefaults());

    // setting headers
    response.setStatus(HttpServletResponse.SC_OK);
    response.addHeader("Content-Disposition",
        "attachment; filename=\"" + BaseConstants.PERSONAL_DATA_ZIP_FILENAME + "\"");

    ZipOutputStream zipOutputStream = new ZipOutputStream(response.getOutputStream());
    addZipEntry(zipOutputStream, openExportDdl(), ddlFileName);
    InputStream dmlInputStream = new ByteArrayInputStream(sqlStatement.toString().getBytes(StandardCharsets.UTF_8));
    addZipEntry(zipOutputStream, dmlInputStream, "gt_data.sql");
    for (Map.Entry<String, String> textEntry : zipTextEntries.entrySet()) {
      addZipEntry(zipOutputStream, new ByteArrayInputStream(textEntry.getValue().getBytes(StandardCharsets.UTF_8)),
          textEntry.getKey());
    }
    zipOutputStream.close();
  }

  /**
   * Opens the schema used to restore the personal-data export into an empty database. Hosts with their own schema
   * override this method; the default preserves the released Grafioschtrader schema resource.
   *
   * @return the DDL stream, closed by the ZIP writer
   * @throws IOException if the schema resource cannot be opened
   */
  protected InputStream openExportDdl() throws IOException {
    return resourceLoader.getResource("classpath:db/migration/gt_ddl.sql").getInputStream();
  }

  /**
   * @return installation defaults needed after the exported rows and migration history have been restored
   * @throws IOException if an application cannot read its bundled defaults
   */
  protected String restoreDefaults() throws IOException {
    return "";
  }

  /**
   * Adds a new entry to the ZIP output stream from an input stream. Reads data from the input stream and writes it to
   * the ZIP entry using a buffer.
   *
   * @param zos       the ZIP output stream to write to
   * @param in        the input stream to read data from
   * @param entryName the name of the ZIP entry
   * @throws IOException if an I/O error occurs during reading or writing
   */
  private void addZipEntry(ZipOutputStream zos, InputStream in, String entryName) throws IOException {
    byte buffer[] = new byte[16384];
    zos.putNextEntry(new ZipEntry(entryName));
    int length;
    while ((length = in.read(buffer)) >= 0) {
      zos.write(buffer, 0, length);
    }
    in.close();
    zos.closeEntry();
  }

  /** Export and account deletion must never combine the user's identity with a switched tenant's data. */
  private void assertHomeTenant(User user) {
    if (!Objects.equals(user.getActualIdTenant(), user.getIdTenant())) {
      throw new GeneralNotTranslatedWithArgumentsException("g.account.operation.home.tenant.only", null);
    }
  }
}
