package grafiosch.repository;

import java.util.Set;

import grafiosch.dto.AccountDeletionEligibility;
import grafiosch.entities.User;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Custom repository interface for tenant-specific data operations. Provides functionality for data deletion and export
 * operations.
 */
public interface TenantBaseCustom {

  /**
   * Deletes all personal data and user account for the currently authenticated user. This operation removes all
   * user-specific data from the system and cannot be undone.
   *
   * @throws Exception if the deletion operation fails or user is not authenticated
   */
  void deleteMyDataAndUserAccount() throws Exception;

  /**
   * Read-only evaluation of whether the given user may delete their own account. Returns the same conditions that
   * {@link #deleteMyDataAndUserAccount()} enforces (still managing clients, or others still reading the home tenant),
   * so the frontend can warn the user up front instead of submitting a deletion that would be rejected. Changes no
   * data.
   *
   * @param user the user whose self-deletion eligibility is evaluated
   * @return the deletion eligibility (DELETABLE, HAS_CLIENTS or HAS_VIEWERS)
   */
  AccountDeletionEligibility getAccountDeletionEligibility(User user);

  /**
   * Deletes all data, the tenant and the user account of the given managed client. Uses the same complete-deletion
   * engine as {@link #deleteMyDataAndUserAccount()} but for an explicitly supplied user instead of the authenticated
   * user, so an advisor can remove a client they manage. Authorization (the advisor must hold a MANAGE grant on the
   * client's tenant) must be checked by the caller. Cannot be undone.
   *
   * @param clientUser the read-only client user whose tenant and account are to be deleted
   * @throws Exception if the deletion operation fails
   */
  void deleteManagedClientData(User clientUser) throws Exception;

  /**
   * Exports all personal data for the currently authenticated user as a ZIP file. The ZIP contains SQL scripts with
   * table structures and user data.
   *
   * @param response the HTTP response to write the ZIP file to
   * @throws Exception if the export operation fails or user is not authenticated
   */
  void getExportPersonalDataAsZip(HttpServletResponse response) throws Exception;

  /**
   * Removes what references a demo account from outside its own tenant data: the managed clients it created, every
   * grant it holds or that others hold on its tenant, and the read-only viewer logins on its tenant. Part of the
   * nightly reset of a demo account.
   *
   * @param demo             the freshly loaded demo user
   * @param protectedTenants the tenants of the demo sources, which no reset may touch
   * @throws IllegalArgumentException when the user is not a resettable demo account
   * @throws Exception                if a client deletion fails
   */
  void resetDemoAccountRelations(User demo, Set<Integer> protectedTenants) throws Exception;

  /**
   * Deletes all tenant data of a demo account while its user, tenant, role and per-user limit rows stay, so that the
   * copy of its source can follow in the same transaction. Simulation environments of the tenant are removed first.
   *
   * @param demo             the freshly loaded demo user
   * @param protectedTenants the tenants of the demo sources, which no reset may touch
   * @throws IllegalArgumentException when the user is not a resettable demo account
   * @throws Exception                if the deletion fails, for example while a simulation run is active
   */
  void deleteDemoTenantData(User demo, Set<Integer> protectedTenants) throws Exception;

  /**
   * Deletes a read-only viewer login that shares the tenant of its owner, together with its own rows and the
   * references other users hold on it. The data of the shared tenant stays.
   *
   * @param viewer the viewer login
   * @throws IllegalArgumentException when the user is not a read-only login
   */
  void deleteViewerLogin(User viewer);
}
