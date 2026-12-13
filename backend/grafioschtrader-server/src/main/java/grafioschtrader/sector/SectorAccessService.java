package grafioschtrader.sector;

import java.util.Objects;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.SecurityJpaRepository;

/** Uses the active tenant for panel access and the instrument's entire audience for a proxy chain. */
@Service
public class SectorAccessService {
  private final SecurityJpaRepository securities;
  private final FeatureConfig features;

  public SectorAccessService(SecurityJpaRepository securities, FeatureConfig features) {
    this.securities = securities;
    this.features = features;
  }

  /**
   * @param idSecuritycurrency instrument requested by a report or the sector panel
   * @return whether the authenticated user may see its composition in the active tenant
   */
  public boolean canRead(Integer idSecuritycurrency) {
    var user = reader();
    return user != null
        && securities.findById(idSecuritycurrency).filter(s -> readable(s, user.getIdTenant())).isPresent();
  }

  /**
   * Checks the read access for an instrument a report has already loaded, so a report of many positions needs no
   * further lookup per position.
   *
   * @param security instrument already loaded with the positions or their proxy targets
   * @return whether the active tenant can read its profile without another database lookup
   */
  public boolean canRead(Security security) {
    var user = reader();
    return user != null && readable(security, user.getIdTenant());
  }

  private User reader() {
    var user = currentUser();
    return features.isSector() && user != null && !user.isTenantAccessForbidden() ? user : null;
  }

  /** A null audience represents a public instrument. Even an administrator cannot expose a private target. */
  static boolean readable(Security target, Integer audience) {
    return target.getIdTenantPrivate() == null || Objects.equals(audience, target.getIdTenantPrivate());
  }

  User editor() {
    User user = currentUser();
    if (!features.isSector() || user == null || user.isTenantAccessForbidden() || user.isTenantAccessReadOnly()
        || user.isHomeTenantReadOnly() && Objects.equals(user.getIdTenant(), user.getActualIdTenant())) {
      throw new AccessDeniedException("Sector editing unavailable");
    }
    return user;
  }

  Security lockForWrite(User user, Integer id) {
    Security security = securities.findByIdForSecurityAction(id).orElseThrow();
    if (security.getIdTenantPrivate() == null ? !UserAccessHelper.isAdmin(user)
        : !readable(security, user.getIdTenant())) {
      throw new AccessDeniedException("No write access to this sector profile");
    }
    if (SectorProxyService.excluded(security)) {
      throw new DataViolationException("id.securitycurrency", "gt.sector.unsupported", null);
    }
    return security;
  }

  private static User currentUser() {
    var auth = SecurityContextHolder.getContext().getAuthentication();
    return auth != null && auth.isAuthenticated() && auth.getDetails() instanceof User user ? user : null;
  }
}
