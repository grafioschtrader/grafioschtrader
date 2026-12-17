package grafioschtrader.defect;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Whether the caller may delete a defective security from the instrument defects tab, and from how many watchlists the
 * deletion would remove it.
 *
 * @param deletable                  true for a security the caller may edit that nothing but watchlists refers to
 * @param watchlistCount             number of watchlists of all tenants that contain the security
 * @param otherTenantWatchlistCount  number of those watchlists that belong to other tenants
 */
@Schema(description = """
    Whether the caller may delete a defective security, which is only offered for an instrument that nothing but
    watchlists refers to, and the watchlists the deletion would remove it from.""")
public record InstrumentDeletionCheck(
    @Schema(description = """
        True for a security the caller may edit that has no transactions, security actions, derived instruments or
        other references besides watchlists""") boolean deletable,
    @Schema(description = "Number of watchlists of all tenants that contain the security") int watchlistCount,
    @Schema(description = "Number of those watchlists that belong to other tenants") int otherTenantWatchlistCount) {
}
