package grafioschtrader.ppimport;

import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Component;

import grafiosch.BaseConstants;
import grafiosch.entities.User;
import grafiosch.exceptions.RequestLimitAndSecurityBreachException;
import grafiosch.security.TenantAccessResolver;
import grafiosch.service.UserService;
import grafiosch.types.TenantAccessLevel;

/**
 * Authorizes the submitter of a background import again when its worker starts, as the token filter does for every
 * request: the account must still be usable, its credentials unchanged, and the tenant it acted for still writable.
 */
@Component
class PpImportOwners {
  private final UserService users;
  private final TenantAccessResolver access;

  PpImportOwners(UserService users, TenantAccessResolver access) {
    this.users = users;
    this.access = access;
  }

  /**
   * Load the submitter as the worker's user, acting for the tenant of the submission.
   *
   * @param owner identity captured at submission
   * @return user with its current access to the tenant, read-only when the access no longer allows writing
   * @throws SecurityException if the account is locked or deleted, or its credentials changed
   */
  User reload(PpImportJobs.Owner owner) {
    User user;
    try {
      user = (User) users.loadUserByUserIdAndCheckUsername(owner.idUser(), owner.username());
    } catch (AuthenticationException | RequestLimitAndSecurityBreachException _) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    if (user.getAuthVersion() != owner.authVersion()) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    if (!Integer.valueOf(owner.idTenant()).equals(user.getIdTenant())) {
      user.setActualIdTenant(user.getIdTenant());
      user.setIdTenant(owner.idTenant());
    }
    var decision = access.decide(user, user.getActualIdTenant(), user.getIdTenant());
    user.setTenantAccessForbidden(!decision.isAllowed());
    user.setTenantAccessReadOnly(!decision.isAllowed() || decision.level() == TenantAccessLevel.READ);
    return user;
  }
}
