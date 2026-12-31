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
import grafioschtrader.dto.SecurityActionHintDtos.HintDecision;
import grafioschtrader.dto.SecurityActionHintDtos.HintDetail;
import grafioschtrader.dto.SecurityActionHintDtos.HintResolution;
import grafioschtrader.dto.SecurityActionHintDtos.ResolutionStep;
import grafioschtrader.dto.SecurityActionHintDtos.ResolutionStepKind;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.gtnet.GTNetExchangeKindType;
import grafioschtrader.gtnet.SecurityActionDatasetProvider;
import grafioschtrader.gtnet.SecurityActionPeerService;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1.Action;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1.Allotment;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1.Query;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.SecurityActionHintReason;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecurityActionQuestion;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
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
            "fund-composition:1", "security-dividend:1");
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

  @Test
  @DisplayName("A recorded ISIN change is compared with the peers although its instrument is replaced")
  void findsAWronglyRecordedIsinChange() {
    record(a, b, STEP_1, 5, 1);
    record(b, c, STEP_2, 2, 1);
    Map<String, Function<List<String>, List<Action>>> peers = new LinkedHashMap<>();
    peers.put("one.example",
        isins -> isins.contains(a.getIsin()) ? List.of(action("ISIN_CHANGE", a, b, 8, 1)) : List.of());
    peers.put("two.example", _ -> List.of(shifted(action("ISIN_CHANGE", b, c, 2, 1), 2)));
    // Only the last successor is still in use, the error lies two instruments before it
    service(peers).checkDefective(List.of(c.getId()));

    assertThat(hintOf(b)).as("a date two days off is the same event").isNull();
    assertThat(hintOf(c)).isNull();
    HintDetail detail = resource.getHint(hintOf(a).getId());
    assertThat(detail.hint().state()).isEqualTo(SecurityActionHintState.NEEDS_INPUT);
    assertThat(detail.hint().needsResolution()).isTrue();
    assertThat(detail.questions()).containsExactly(SecurityActionQuestion.RECORDED_DIFFERENTLY);
    assertThat(detail.drafts()).isEmpty();
    HintResolution resolution = resource.getHintResolution(hintOf(a).getId());
    assertThat(resolution.recorded()).extracting(SecurityActionStep::fromFactor).containsExactly(5);
    assertThat(resolution.reported()).singleElement().satisfies(step -> {
      assertThat(step.fromFactor()).isEqualTo(8);
      assertThat(step.origins()).containsExactly("one.example");
    });
    assertThat(resolution.steps()).filteredOn(step -> !step.done()).extracting(ResolutionStep::kind).containsExactly(
        ResolutionStepKind.RESOLUTION_DELETE, ResolutionStepKind.RESOLUTION_RECORD,
        ResolutionStepKind.RESOLUTION_APPLY);

    resource.decideHint(hintOf(a).getId(),
        new HintDecision(hintOf(a).getRevision(), SecurityActionHintReason.WRONG_HINT));
    service(peers).checkDefective(List.of(c.getId()));
    assertThat(hintOf(a).getState()).as("the same report does not open the case again")
        .isEqualTo(SecurityActionHintState.DISMISSED);
    peers.put("one.example", _ -> List.of(shifted(action("ISIN_CHANGE", a, b, 5, 1), 6)));
    service(peers).checkDefective(List.of(c.getId()));
    assertThat(hintOf(a).getState()).as("another report does").isEqualTo(SecurityActionHintState.NEEDS_INPUT);
    peers.put("one.example", _ -> List.of(action("ISIN_CHANGE", a, b, 5, 1)));
    service(peers).checkDefective(List.of(c.getId()));
    assertThat(hintOf(a).getState()).as("the peer has corrected its action")
        .isEqualTo(SecurityActionHintState.RECORDED);
  }

  @Test
  @DisplayName("A variant that was not chosen when recording from the case does not return as a contradiction")
  void aRejectedVariantIsDecided() throws Exception {
    Map<String, Function<List<String>, List<Action>>> peers = new LinkedHashMap<>();
    peers.put("one.example", _ -> List.of(action("ISIN_CHANGE", a, b, 5, 1)));
    peers.put("two.example", _ -> List.of(action("ISIN_CHANGE", a, b, 8, 1)));
    service(peers).checkDefective(List.of(a.getId()));
    HintDetail detail = resource.getHint(hintOf(a).getId());
    assertThat(detail.questions()).containsExactly(SecurityActionQuestion.DIFFERENT_TERMS);
    Integer idAction = resource.createSecurityAction(request(a, b, STEP_1, 5, 1), detail.hint().idSecurityActionHint(),
        detail.hint().revision(), detail.drafts().getFirst().stepKey()).getBody().getId();
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.RECORDED);
    service(peers).checkDefective(List.of(b.getId()));
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.RECORDED);

    resource.deleteSecurityAction(idAction);
    record(a, b, STEP_1, 3, 1);
    assertThat(hintOf(a).getState()).as("recorded without the case, unlike both reports")
        .isEqualTo(SecurityActionHintState.NEEDS_INPUT);
  }

  @Test
  @DisplayName("Another successor, kind or cash amount contradicts a recorded replacement, a missing name does not")
  void namesEveryContradiction() {
    SecurityActionStep merger = step(SecurityActionStepEvent.MERGER, STEP_1, a, b.getIsin(), "CHF", 2, 1, 7.5);
    assertThat(
        List.of(merger, step(SecurityActionStepEvent.MERGER, STEP_1.minusDays(5), a, b.getIsin(), "CHF", 4, 2, 7.5),
            step(SecurityActionStepEvent.MERGER, STEP_1, a, b.getIsin(), "CHF", 1000, 501, 7.5),
            step(SecurityActionStepEvent.MERGER, STEP_1, a, null, null, 2, 1, null).withSuccessorName("Successor"),
            step(SecurityActionStepEvent.SPIN_OFF, STEP_1, a, null, null, null, null, null)))
                .noneMatch(step -> SecurityActionChainService.contradicts(merger, step));
    assertThat(List.of(isinChange(a, b, STEP_1, 2, 1),
        step(SecurityActionStepEvent.MERGER, STEP_1, a, c.getIsin(), "CHF", 2, 1, 7.5),
        step(SecurityActionStepEvent.MERGER, STEP_1, a, b.getIsin(), "USD", 2, 1, 7.5),
        step(SecurityActionStepEvent.MERGER, STEP_1, a, b.getIsin(), "CHF", 3, 1, 7.5),
        step(SecurityActionStepEvent.MERGER, STEP_1, a, b.getIsin(), "CHF", 2, 1, 7.6),
        step(SecurityActionStepEvent.MERGER, STEP_1, a, b.getIsin(), "CHF", 2, 1, null),
        step(SecurityActionStepEvent.MERGER, STEP_1.plusDays(6), a, b.getIsin(), "CHF", 2, 1, 7.5)))
            .allMatch(step -> SecurityActionChainService.contradicts(merger, step));
  }

  private static Action shifted(Action action, int days) {
    return new Action(action.type(), action.actionDate().plusDays(days), action.isinOld(), action.currencyOld(),
        action.isinNew(), action.currencyNew(), action.fromFactor(), action.toFactor(), action.fractionPrice(),
        action.cashAmount(), action.allotments());
  }

  @Test
  @DisplayName("The tax treatment of every target travels with a spin-off, an unknown one is no statement")
  void transfersTaxTreatments() {
    var request = new grafioschtrader.entities.SecurityAction();
    request.setActionType(SecurityActionType.SPIN_OFF);
    request.setSecurityOld(a);
    request.setIsinOld(a.getIsin());
    request.setActionDate(STEP_1);
    request.addAllotment(allotment(b, SpinOffTaxTreatmentDe.COST_SPLIT, 0.25));
    request.addAllotment(allotment(c, SpinOffTaxTreatmentDe.TAXABLE_DISTRIBUTION, null));
    save(request);
    Action sent = provider.answer(new Query(List.of(a.getIsin()))).body().actions().getFirst();
    jdbc.update("""
        DELETE l FROM security_action_allotment l JOIN security_action s ON s.id_security_action = l.id_security_action
        WHERE s.isin_old = ?""", a.getIsin());
    jdbc.update("DELETE FROM security_action WHERE isin_old = ?", a.getIsin());

    List<Allotment> strange = sent.allotments().stream().map(target -> new Allotment(target.isinNew(),
        target.currencyNew(), target.fromFactor(), target.toFactor(), target.costAllocation(), "NEW_TREATMENT", 7.0))
        .toList();
    Action newer = new Action(sent.type(), sent.actionDate(), sent.isinOld(), sent.currencyOld(), sent.isinNew(),
        sent.currencyNew(), sent.fromFactor(), sent.toFactor(), sent.fractionPrice(), sent.cashAmount(), strange);
    service(Map.of("one.example", _ -> List.of(sent), "newer.example", _ -> List.of(newer))).checkCase(caseOf(a));

    assertThat(resource.getHint(hintOf(a).getId()).drafts().getFirst().allotments())
        .extracting(target -> target.isinNew() + " " + target.taxTreatmentDe() + " " + target.costAllocationDe())
        .containsExactlyInAnyOrder(b.getIsin() + " COST_SPLIT 0.25", c.getIsin() + " TAXABLE_DISTRIBUTION null");
  }

  private static SecurityActionAllotment allotment(Security child, SpinOffTaxTreatmentDe treatment, Double share) {
    SecurityActionAllotment allotment = new SecurityActionAllotment();
    allotment.setSecurityNew(child);
    allotment.setIsinNew(child.getIsin());
    allotment.setFromFactor(10);
    allotment.setToFactor(1);
    allotment.setCostAllocation(0.2);
    allotment.setTaxTreatmentDe(treatment);
    allotment.setCostAllocationDe(share);
    return allotment;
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
