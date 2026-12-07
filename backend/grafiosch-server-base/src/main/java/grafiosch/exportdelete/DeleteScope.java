package grafiosch.exportdelete;

/**
 * Extent of a deletion run by {@link MySqlDeleteMyData}. All scopes walk the same export definitions, so a table that
 * the account deletion reaches is reached by every scope that needs it; the scope only filters the definitions.
 */
public enum DeleteScope {
  /** The whole account: every definition, including the tenant, the users of the tenant and their roles. */
  ACCOUNT,
  /**
   * All data of the tenant and of its owner, but the account stays usable: the rows of {@code tenant}, {@code user},
   * {@code user_role} and {@code entity_limit} are kept. Tables an account deletion leaves to {@code ON DELETE CASCADE}
   * are emptied explicitly, because the tenant and user rows that would trigger those cascades remain. Used by the
   * nightly reset of the demo accounts.
   */
  TENANT_DATA,
  /**
   * Only what belongs to the user itself and the references other users hold on it, never data of its tenant. The
   * caller deletes the {@code user} row afterwards. Used for a read-only viewer login that shares the tenant of its
   * owner.
   */
  USER
}
