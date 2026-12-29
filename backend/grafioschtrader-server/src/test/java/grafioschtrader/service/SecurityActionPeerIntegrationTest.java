package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import grafiosch.entities.GNet;
import grafiosch.gnet.dataset.GNetDatasetClient;
import grafiosch.gnet.dataset.GNetDatasetContract;
import grafiosch.gnet.dataset.GNetDatasetRegistry;
import grafiosch.gnet.dataset.GNetDatasetResult;
import grafiosch.gnet.dataset.GNetDatasetSession;
import grafiosch.gnet.dataset.GNetDatasetSupplier;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.GTNetExchangeKindType;
import grafioschtrader.gtnet.SecurityActionDatasetProvider;
import grafioschtrader.gtnet.SecurityActionPeerService;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1.Action;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1.Query;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.SecurityActionHintState;
import tools.jackson.databind.ObjectMapper;

/** The dataset security-action on both sides; only the transport between the instances is replaced. */
@GTIntegrationTestContext
class SecurityActionPeerIntegrationTest extends SecurityActionHintTestBase {

  @Autowired
  private SecurityActionDatasetProvider provider;
  @Autowired
  private GNetDatasetRegistry registry;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private SecurityActionChainService chain;
  @Autowired
  private ObjectMapper objectMapper;

  @Test
  @DisplayName("Every dataset GT registers is known; a released one keeps name, version and kind")
  void registeredDatasets() {
    assertThat(registry.getAllProviders()).extracting(p -> p.dataset().name() + ":" + p.dataset().version())
        .containsExactlyInAnyOrder("security-action:1", "security-state:1", "equity-sector:1", "fund-inventory:1",
            "fund-composition:1");
    assertThat(SecurityActionDatasetV1.DATASET.kind()).isEqualTo(GTNetExchangeKindType.SECURITY_METADATA);
    assertThat(EquitySectorDatasetV1.DATASET.kind()).isEqualTo(GTNetExchangeKindType.SECTOR_DATA);
  }

  @Test
  @DisplayName("One question returns the chain with its effective ratio, once per action and without a note")
  void suppliesTheChain() {
    var first = request(a, b, STEP_1, null, null);
    first.setNote("only for this instance");
    save(first);
    record(b, c, STEP_2, 10, 2);
    var answer = provider.answer(new Query(List.of(a.getIsin(), b.getIsin(), a.getIsin(), "CH0000000000")));
    assertThat(answer.body().actions()).extracting(Action::isinOld).containsExactly(a.getIsin(), b.getIsin());
    assertThat(answer.body().actions()).extracting(action -> action.fromFactor() + ":" + action.toFactor())
        .containsExactly("1:1", "5:1");
    assertThat(objectMapper.writeValueAsString(answer.body())).doesNotContain("only for this instance", "null");
  }

  @Test
  @DisplayName("Nothing that names a private instrument is supplied")
  void suppliesNoPrivateInstrument() {
    record(a, b, STEP_1, 5, 1);
    record(b, c, STEP_2, 2, 1);
    Integer idTenant = jdbc.queryForObject("SELECT MIN(id_tenant) FROM tenant", Integer.class);
    change(b, security -> security.setIdTenantPrivate(idTenant));
    assertThat(provider.answer(new Query(List.of(a.getIsin(), b.getIsin()))).body().actions()).isEmpty();
  }

  @Test
  @DisplayName("Two peers complete each other; what cannot be trusted is left out")
  void combinesTheAnswersOfThePeers() {
    Map<String, Function<List<String>, List<Action>>> peers = new LinkedHashMap<>();
    List<List<String>> askedOne = new ArrayList<>();
    peers.put("one.example", isins -> {
      askedOne.add(isins);
      return isins.contains(a.getIsin())
          ? Arrays.asList(action("ISIN_CHANGE", a, b, 5, 1), action("NEW_KIND_OF_ACTION", a, d, 1, 1), null,
              action("ISIN_CHANGE", a, d, 0, 1), action("ISIN_CHANGE", d, a, 1, 1))
          : List.of();
    });
    peers.put("two.example",
        isins -> isins.contains(b.getIsin()) ? List.of(action("ISIN_CHANGE", b, c, 2, 1)) : List.of());
    service(peers).checkCase(caseOf(a));

    var detail = resource.getHint(hintOf(a).getId());
    assertThat(detail.hint().state()).isEqualTo(SecurityActionHintState.READY);
    assertThat(detail.steps()).extracting(view -> view.step().isinOld() + view.step().origins())
        .containsExactly(a.getIsin() + "[one.example]", b.getIsin() + "[two.example]");
    assertThat(askedOne).as("the successor is asked for in a second round").containsExactly(List.of(a.getIsin()),
        List.of(b.getIsin()));
  }

  /** Records without the check of the applications, so that the note reaches the database. */
  private void save(grafioschtrader.entities.SecurityAction request) {
    try {
      resource.createSecurityAction(request, null, null, null);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private Integer caseOf(Security security) {
    hintService.reportRedirect(security,
        new grafioschtrader.connector.instrument.IsinRedirectException("moved", security.getIsin(), c.getIsin(), 301),
        (byte) 1, SecurityActionHintService.now());
    return hintOf(security).getId();
  }

  private static Action action(String type, Security old, Security successor, int from, int to) {
    return new Action(type, old.getName().endsWith("0") ? STEP_1 : STEP_2, old.getIsin(), old.getCurrency(),
        successor.getIsin(), successor.getCurrency(), from, to, null, null, null);
  }

  private SecurityActionPeerService service(Map<String, Function<List<String>, List<Action>>> peers) {
    GNetDatasetClient client = new GNetDatasetClient(null, null, null, null, null, null, null, null, null) {
      @Override
      public <I, M> List<GNetDatasetSupplier<I, M>> suppliers(GNetDatasetSession session,
          GNetDatasetContract<I, M> contract) {
        return peers.keySet().stream().map(domain -> {
          GNet peer = new GNet();
          peer.setDomainRemoteName(domain);
          return new GNetDatasetSupplier<>(peer, contract.readers().getFirst());
        }).toList();
      }

      @Override
      public int batchSize(GNetDatasetSupplier<?, ?> supplier) {
        return 50;
      }

      @Override
      @SuppressWarnings("unchecked")
      public <I, M> GNetDatasetResult<M> ask(GNetDatasetSession session, GNetDatasetSupplier<I, M> supplier, I input) {
        return new GNetDatasetResult.Success<>(
            (M) peers.get(supplier.peer().getDomainRemoteName()).apply((List<String>) input));
      }
    };
    return new SecurityActionPeerService(client, securities, hints, hintService, chain,
        new SecurityActionStepCheck(securities));
  }
}
