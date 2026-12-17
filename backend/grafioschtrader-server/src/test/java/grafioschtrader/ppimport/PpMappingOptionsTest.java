package grafioschtrader.ppimport;

import static org.assertj.core.api.Assertions.*;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.dto.PpAnalysisResult.AccountRow;
import grafioschtrader.dto.PpAnalysisResult.Proposal;
import grafioschtrader.dto.PpImportMapping;
import grafioschtrader.dto.PpImportMapping.DepotChoice;
import grafioschtrader.dto.PpImportMapping.Group;
import tools.jackson.databind.json.JsonMapper;

/** Checks the editor's dependent choices and the boundary between rollback and commit without a database. */
@DisplayName("PP mapping options")
class PpMappingOptionsTest {
  private static final List<String> MAIN = List.of("a", "d");
  private static final List<String> OTHER = List.of("b");
  private static final List<Proposal> PROPOSALS = List.of(
      new Proposal("Main", "EUR", "EUR",
          List.of(new AccountRow("d", "Depot", true, null, null, false, false, "", null, null), cash("a"))),
      new Proposal("Other", "EUR", "EUR", List.of(cash("b"))));

  private static AccountRow cash(String id) {
    return new AccountRow(id, id, false, "EUR", 0d, false, false, null, null, null);
  }

  private PpImportMapping mapping(List<String> merge) {
    return new PpImportMapping(
        List.of(new Group(OTHER, "Other", "EUR", null, merge), new Group(MAIN, "Main", "EUR", null, null)),
        List.of(new DepotChoice("d", 1, "b", List.of("b"))), List.of());
  }

  @Test
  @DisplayName("Restricts targets and drops stale accounts when aMerge is undone")
  void restrictsTargetsAndDropsStaleAccountsWhenAMergeIsUndone() {
    var merged = PpMappingOptions.derive(PROPOSALS, mapping(MAIN), Set.of());
    assertThat(merged.groups().getFirst().targets()).isEmpty();
    assertThat(merged.groups().getLast().merge()).isEqualTo("a");
    assertThat(merged.depots().getFirst().settlement()).isEqualTo("b");
    assertThat(merged.connections()).singleElement().satisfies(c -> assertThat(c.cash()).isEqualTo("b"));
    var separate = PpMappingOptions.derive(PROPOSALS, mapping(null), Set.of());
    assertThat(separate.connections()).isEmpty();
    assertThat(separate.depots().getFirst().settlement()).isNull();
    assertThat(separate.groups().getFirst().targets()).hasSize(1);
    assertThatThrownBy(() -> PpMappingOptions.derive(PROPOSALS, mapping(OTHER), Set.of()))
        .isInstanceOf(DataViolationException.class);
  }

  @Test
  @DisplayName("Receipt is single use and bound to the principal file and choices")
  void receiptIsSingleUseAndBoundToThePrincipalFileAndChoices() {
    var proofs = new PpDryRunProof(JsonMapper.builder().build());
    String file = PpDryRunProof.fileDigest(new byte[] { 1 });
    var choices = mapping(null);
    assertThatThrownBy(
        () -> proofs.consume(proofs.issue(1, 2, file, choices, "UTC"), 1, 2, file, choices, "Europe/Zurich"))
            .isInstanceOf(DataViolationException.class);
    var token = proofs.issue(1, 2, file, choices, "UTC");
    proofs.consume(token, 1, 2, file, mapping(null), "UTC");
    assertThatThrownBy(() -> proofs.consume(token, 1, 2, file, choices, "UTC"))
        .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(() -> proofs.consume(null, 1, 2, file, choices, "UTC"))
        .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(() -> proofs.consume(proofs.issue(1, 2, file, choices, "UTC"), 2, 2, file, choices, "UTC"))
        .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(() -> proofs.consume(proofs.issue(1, 2, file, choices, "UTC"), 1, 1, file, choices, "UTC"))
        .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(() -> proofs.consume(proofs.issue(1, 2, file, choices, "UTC"), 1, 2,
        PpDryRunProof.fileDigest(new byte[] { 2 }), choices, "UTC")).isInstanceOf(DataViolationException.class);
    assertThatThrownBy(() -> proofs.consume(proofs.issue(1, 2, file, choices, "UTC"), 1, 2, file, mapping(MAIN), "UTC"))
        .isInstanceOf(DataViolationException.class);
  }
}
