package grafioschtrader.algo;

import java.util.ArrayList;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/** Account-oriented opening state; proceeds are recomputed when creating the environment. */
@Schema(description = "Simulation opening balances and problems to resolve before creation")
public class SimulationPreviewDto {
  public List<AccountBalance> accounts = new ArrayList<>();
  public List<UnresolvedPosition> unresolvedPositions = new ArrayList<>();
  @Schema(description = "Problems that prevent the creation, such as an opening position without a price")
  public List<String> errors = new ArrayList<>();
  @Schema(description = """
      Findings the user should see before creating, already translated. They do not prevent the creation, because the
      replay offers a way around them - for custody fees the cash account named in the opening YAML of a run.""")
  public List<String> warnings = new ArrayList<>();

  @Schema(description = "Opening balance in the source cash account currency")
  public record AccountBalance(Integer idCashaccount, String name, String currency, double balance,
      @Schema(description = """
          Name of the securities account whose custody fees this account settles, when the account was added with a
          zero balance for that reason only; null for an account the user chose""") String settlesCustodyOf) {
  }

  @Schema(description = "Position requiring an explicit destination cash account")
  public record UnresolvedPosition(String positionKey, String securityName, String securityaccountName, String currency,
      double units, double proceeds) {
  }
}
