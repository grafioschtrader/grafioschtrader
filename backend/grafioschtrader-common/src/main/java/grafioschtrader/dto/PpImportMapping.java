package grafioschtrader.dto;

import java.util.List;

import grafioschtrader.types.CostBasisMethod;
import grafioschtrader.types.PpBondDenomination;
import grafioschtrader.types.PpSplitBasis;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Client choices for a fresh upload. All source identifiers are checked against that upload.")
public record PpImportMapping(@Schema(description = "One entry per original portfolio proposal.") List<Group> groups,
    @Schema(description = "One plan and account assignment per depot.") List<DepotChoice> depots,
    @Schema(description = "Instrument choices excluding omitted watchlist members.") List<Selection> securities) {

  @Schema(description = "Component and merge target are sorted sets of all account UUIDs in each component.")
  public record Group(@Schema(description = "Sorted PP account UUIDs identifying this group.") List<String> members,
      @Schema(description = "Requested portfolio name.") String name,
      @Schema(description = "Portfolio reporting currency.") String currency,
      @Schema(description = "Override or null to inherit the tenant method.") CostBasisMethod method,
      @Schema(description = "Destination members, null or empty for a root.") List<String> merge) {
  }

  @Schema(description = "Trading plan, optional settlement account and connected cash accounts, one per currency.")
  public record DepotChoice(@Schema(description = "PP depot UUID.") String uuid,
      @Schema(description = "GT trading plan key, null until selected.") Integer plan,
      @Schema(description = "Cash account UUID, null to use the PP reference if present.") String settlement,
      @Schema(description = "Explicit cash accounts, at most one per currency, null or empty if unused.") List<String> connected) {
  }

  @Schema(description = "Visible GT listing and explicit decisions about adjusted shares and bond denomination.")
  public record Selection(@Schema(description = "PP instrument UUID.") String uuid,
      @Schema(description = "Selected visible GT listing, null while editing.") Integer idSecuritycurrency,
      @Schema(description = "Share basis, null when no historical split requires a choice.") PpSplitBasis split,
      @Schema(description = "Bond denomination, null for other securities.") PpBondDenomination bond,
      @Schema(description = "Omit this security in a funded import") Boolean exclude) {
    public Selection(String uuid, Integer idSecuritycurrency, PpSplitBasis split, PpBondDenomination bond) {
      this(uuid, idSecuritycurrency, split, bond, null);
    }

    public boolean excluded() {
      return Boolean.TRUE.equals(exclude);
    }
  }
}
