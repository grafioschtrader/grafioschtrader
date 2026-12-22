package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.repository.RoleJpaRepository;
import grafioschtrader.connector.instrument.IsinRedirectException;
import grafioschtrader.dto.SecurityActionHintDtos.HintDecision;
import grafioschtrader.dto.SecurityActionHintDtos.HintDetail;
import grafioschtrader.dto.SecurityActionProposal;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.dto.SecuritysplitDeleteAndCreateMultiple;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.service.SecurityActionHintService.PeerAnswer;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.SecurityActionHintReason;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecurityActionQuestion;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SpecialInvestmentInstruments;

@GTIntegrationTestContext
class SecurityActionHintIntegrationTest extends SecurityActionHintTestBase {
  private static final LocalDateTime REQUEST = LocalDateTime.of(2026, 12, 1, 5, 0);

  @Autowired
  private SecurityActionChainService chain;
  @Autowired
  private SecuritysplitJpaRepository splits;
  @Autowired
  private RoleJpaRepository roles;

  @Test
  @DisplayName("Simultaneous redirects of the dividend and split load open one case that counts both")
  void simultaneousRedirectsOpenOneCase() throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      for (byte source : new byte[] { SecurityActionHint.SOURCE_DIVIDEND, SecurityActionHint.SOURCE_SPLIT }) {
        executor.submit(() -> {
          start.await();
          report(a, c, source, REQUEST);
          return null;
        });
      }
      start.countDown();
    }
    SecurityActionHint hint = hintOf(a);
    assertThat(hint.getSources()).isEqualTo((byte) 3);
    assertThat(hint.getOccurrences()).isEqualTo(2);
    assertThat(hint.getIsinTarget()).isEqualTo(c.getIsin());
    assertThat(hint.getState()).isEqualTo(SecurityActionHintState.OPEN);
  }

  @Test
  @DisplayName("A load that has locked the instrument reports after its transaction, even when that is rolled back")
  void reportWaitsForTheTransactionOfTheLoad() {
    assertThatThrownBy(() -> inTransaction(() -> {
      jdbc.update("UPDATE security SET retry_split_load = 1 WHERE id_securitycurrency = ?", a.getId());
      report(a, b, SecurityActionHint.SOURCE_SPLIT, REQUEST);
      assertThat(hintOf(a)).isNull();
      throw new IllegalArgumentException("load failed");
    })).isInstanceOf(IllegalArgumentException.class);
    assertThat(hintOf(a).getIsinTarget()).isEqualTo(b.getIsin());
  }

  @Test
  @DisplayName("The redirect of the latest request decides the target and reopens a dismissed case")
  void latestRequestDecidesTheTarget() {
    report(a, c, SecurityActionHint.SOURCE_DIVIDEND, REQUEST);
    report(a, b, SecurityActionHint.SOURCE_SPLIT, REQUEST.minusSeconds(1));
    assertThat(hintOf(a).getIsinTarget()).as("an answer that was overtaken").isEqualTo(c.getIsin());

    SecurityActionHint hint = hintOf(a);
    HintDetail dismissed = resource.decideHint(hint.getId(),
        new HintDecision(hint.getRevision(), SecurityActionHintReason.WRONG_HINT));
    assertThat(dismissed.hint().state()).isEqualTo(SecurityActionHintState.DISMISSED);
    jdbc.update(
        "UPDATE security_action_hint SET decided_at = decided_at - INTERVAL 1 DAY WHERE id_securitycurrency = ?",
        a.getId());
    report(a, c, SecurityActionHint.SOURCE_DIVIDEND, REQUEST.plusDays(1));
    assertThat(hintOf(a).getState()).as("the same target again").isEqualTo(SecurityActionHintState.DISMISSED);
    assertThat(resource.getHint(hint.getId()).hint().stillReported()).isTrue();

    report(a, d, SecurityActionHint.SOURCE_DIVIDEND, REQUEST.plusDays(2));
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.OPEN);
    assertThat(hintOf(a).getReason()).isNull();
    assertThat(hintOf(a).getRevision()).isGreaterThan(dismissed.hint().revision());
  }

  @Test
  @DisplayName("A chain is recorded step by step; what is left moves to the successor and returns after a deletion")
  void recordsAChainStepByStep() throws Exception {
    report(a, c, SecurityActionHint.SOURCE_DIVIDEND, REQUEST);
    peers(a, answer("one.example", List.of(a, b), isinChange(a, b, STEP_1, 5, 1), isinChange(b, c, STEP_2, 2, 1)));
    HintDetail first = resource.getHint(hintOf(a).getId());
    assertThat(first.hint().state()).isEqualTo(SecurityActionHintState.READY);
    assertThat(first.drafts()).singleElement().satisfies(draft -> {
      assertThat(draft.isinNew()).as("the form gets the next step, not the target").isEqualTo(b.getIsin());
      assertThat(draft.origins()).containsExactly("one.example");
    });
    String step = first.drafts().getFirst().stepKey();
    int revision = first.hint().revision();

    assertConflict(
        () -> resource.createSecurityAction(request(a, b, STEP_1, 5, 1), hintOf(a).getId(), revision - 1, step));
    assertConflict(() -> resource.createSecurityAction(request(b, c, STEP_2, 2, 1), hintOf(a).getId(), revision, step));
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM security_action WHERE isin_old IN (?, ?)", Integer.class,
        a.getIsin(), b.getIsin())).isZero();

    var saved = resource.createSecurityAction(request(a, b, STEP_1, 5, 1), hintOf(a).getId(), revision, step).getBody();
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.RECORDED);
    assertThat(hintOf(b).getState()).isEqualTo(SecurityActionHintState.READY);
    assertThat(hintOf(b).getIsinTarget()).isEqualTo(c.getIsin());
    assertThat(resource.getHint(hintOf(b).getId()).drafts()).singleElement()
        .satisfies(draft -> assertThat(draft.isinNew()).isEqualTo(c.getIsin()));

    report(a, c, SecurityActionHint.SOURCE_DIVIDEND, REQUEST.plusDays(1));
    assertThat(hintOf(a).getState()).as("a predecessor reports for the current instrument")
        .isEqualTo(SecurityActionHintState.RECORDED);
    record(b, c, STEP_2, 2, 1);
    assertThat(hintOf(b).getState()).as("recorded without the case").isEqualTo(SecurityActionHintState.RECORDED);
    assertThat(hintOf(c)).as("nothing is left for the last instrument").isNull();

    jdbc.update("DELETE FROM security_action WHERE isin_old = ?", b.getIsin());
    resource.deleteSecurityAction(saved.getIdSecurityAction());
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.READY);
  }

  @Test
  @DisplayName("Peers that disagree need a decision; an answer replaces only what the same peer stated before")
  void peersWithDifferentTerms() {
    peers(a, answer("one.example", List.of(a), isinChange(a, b, STEP_1, 5, 1)),
        answer("two.example", List.of(a), isinChange(a, b, STEP_1, 5, 2)));
    HintDetail different = resource.getHint(hintOf(a).getId());
    assertThat(different.hint().state()).isEqualTo(SecurityActionHintState.NEEDS_INPUT);
    assertThat(different.questions()).containsExactly(SecurityActionQuestion.DIFFERENT_TERMS);
    assertThat(different.drafts()).hasSize(2);

    peers(a, answer("two.example", List.of(a), isinChange(a, b, STEP_1, 10, 2)));
    HintDetail agreed = resource.getHint(hintOf(a).getId());
    assertThat(agreed.hint().state()).as("10 to 2 is 5 to 1").isEqualTo(SecurityActionHintState.READY);
    assertThat(agreed.drafts()).singleElement()
        .satisfies(draft -> assertThat(draft.origins()).containsExactlyInAnyOrder("one.example", "two.example"));

    peers(a, answer("two.example", List.of(a)));
    assertThat(resource.getHint(hintOf(a).getId()).drafts()).singleElement()
        .satisfies(draft -> assertThat(draft.origins()).containsExactly("one.example"));
    int revision = hintOf(a).getRevision();
    peers(a, answer("two.example", List.of(a)));
    assertThat(hintOf(a).getRevision()).as("nothing new").isEqualTo(revision);
  }

  @Test
  @DisplayName("Peers open a case only for a missing action, and an empty answer does not close a redirect")
  void peersWithoutNews() {
    peers(a, answer("one.example", List.of(a)));
    assertThat(hintOf(a)).isNull();
    record(a, b, STEP_1, 5, 1);
    peers(a, answer("one.example", List.of(a), isinChange(a, b, STEP_1, 5, 1)));
    assertThat(hintOf(a)).isNull();
    report(c, d, SecurityActionHint.SOURCE_DIVIDEND, REQUEST);
    peers(c, answer("one.example", List.of(c)));
    assertThat(hintOf(c).getState()).isEqualTo(SecurityActionHintState.OPEN);
  }

  @Test
  @DisplayName("A private instrument has no case, and a case goes with its instrument")
  void casesFollowTheInstrument() {
    report(a, b, SecurityActionHint.SOURCE_DIVIDEND, REQUEST);
    report(c, d, SecurityActionHint.SOURCE_DIVIDEND, REQUEST);
    Integer idTenant = jdbc.queryForObject("SELECT MIN(id_tenant) FROM tenant", Integer.class);
    change(a, security -> security.setIdTenantPrivate(idTenant));
    hintService.refresh(List.of(a.getId()));
    assertThat(hintOf(a)).isNull();
    report(a, b, SecurityActionHint.SOURCE_DIVIDEND, REQUEST.plusDays(1));
    assertThat(hintOf(a)).isNull();
    jdbc.update("DELETE FROM security WHERE id_securitycurrency = ?", c.getId());
    assertThat(hintOf(c)).isNull();
  }

  @Test
  @DisplayName("Another ISIN of the instrument ends the case, and a redirect of the new one starts it over")
  void isinEditedByHand() {
    report(a, b, SecurityActionHint.SOURCE_DIVIDEND, REQUEST);
    int revision = hintOf(a).getRevision();
    jdbc.update("DELETE FROM security WHERE id_securitycurrency = ?", d.getId());
    change(a, security -> security.setIsin(d.getIsin()));
    hintService.refresh(List.of(a.getId()));
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.OBSOLETE);
    a.setIsin(d.getIsin());
    report(a, c, SecurityActionHint.SOURCE_SPLIT, REQUEST.plusDays(1));
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.OPEN);
    assertThat(hintOf(a).getSources()).isEqualTo(SecurityActionHint.SOURCE_SPLIT);
    assertThat(hintOf(a).getRevision()).isGreaterThan(revision);
  }

  @Test
  @DisplayName("Only an administrator reads and decides cases")
  void onlyForAdministrators() {
    report(a, b, SecurityActionHint.SOURCE_DIVIDEND, REQUEST);
    SecurityActionHint hint = hintOf(a);
    assertThat(resource.getHints(null, a.getId(), 0, 10).hints()).hasSize(1);
    assertThat(resource.getHints(List.of(SecurityActionHintState.RECORDED), a.getId(), 0, 10).hints()).isEmpty();
    assertConflict(() -> resource.decideHint(hint.getId(), new HintDecision(hint.getRevision(), null)));
    authenticate("ROLE_ALLEDIT");
    assertThatThrownBy(() -> resource.getHints(null, null, 0, 10)).isInstanceOf(AccessDeniedException.class);
    assertThatThrownBy(() -> resource.getHint(hint.getId())).isInstanceOf(AccessDeniedException.class);
    assertThatThrownBy(() -> resource.askPeers(hint.getId())).isInstanceOf(AccessDeniedException.class);
    assertThatThrownBy(() -> resource.decideHint(hint.getId(),
        new HintDecision(hint.getRevision(), SecurityActionHintReason.WRONG_HINT)))
            .isInstanceOf(AccessDeniedException.class);
  }

  @Test
  @DisplayName("Every contradiction in the proposed steps is named")
  void contradictionsInTheProposal() {
    SecurityActionStep aToB = isinChange(a, b, STEP_1, 5, 1);
    assertThat(questions(c.getIsin(), aToB)).containsExactly(SecurityActionQuestion.TARGET_NOT_REACHED);
    assertThat(questions(null, aToB, isinChange(c, d, STEP_2, 1, 1))).containsExactly(SecurityActionQuestion.GAP);
    assertThat(questions(null, aToB, isinChange(a, c, STEP_2, 1, 1)))
        .containsExactly(SecurityActionQuestion.DIFFERENT_SUCCESSORS);
    assertThat(questions(null, aToB, isinChange(b, a, STEP_2, 1, 1))).contains(SecurityActionQuestion.CYCLE);
    assertThat(questions(null, isinChange(a, b, LocalDate.now().plusDays(3), 1, 1)))
        .containsExactly(SecurityActionQuestion.FUTURE_DATE);
    assertThat(questions(null, step(SecurityActionStepEvent.ISIN_CHANGE, STEP_1, a, b.getIsin(), "USD", 1, 1, null)))
        .containsExactly(SecurityActionQuestion.OTHER_CURRENCY);
    assertThat(questions(null,
        step(SecurityActionStepEvent.SPIN_OFF, STEP_1, a, null, null, null, null, null,
            new SecurityActionStep.Allotment(b.getIsin(), "CHF", 1, 1, null))))
                .containsExactly(SecurityActionQuestion.TERM_MISSING);
    assertThat(questions(null, step(SecurityActionStepEvent.MERGER, STEP_1, a, null, null, null, null, 12.5)))
        .as("a takeover in cash ends the chain").isEmpty();
  }

  @Test
  @DisplayName("A split that keeps the ISIN is ready with date and ratio, and storing it leads to the following step")
  void splitInTheEditorSettlesItsStep() {
    SecurityActionStep split = step(SecurityActionStepEvent.SPLIT, STEP_1, a, null, null, 1, 4, null);
    assertThat(evaluate(null, split).state()).isEqualTo(SecurityActionHintState.READY);
    assertThat(questions(null, step(SecurityActionStepEvent.SPLIT, STEP_1, a, null, null, null, null, null)))
        .containsExactly(SecurityActionQuestion.TERM_MISSING);
    assertThat(questions(null, step(SecurityActionStepEvent.SPLIT, null, a, null, null, 1, 4, null)))
        .containsExactly(SecurityActionQuestion.TERM_MISSING);
    assertThat(questions(null,
        step(SecurityActionStepEvent.REVERSE_SPLIT, LocalDate.now().plusDays(3), a, null, null, 10, 1, null)))
            .containsExactly(SecurityActionQuestion.FUTURE_DATE);

    propose(a, split, isinChange(a, b, STEP_2, 5, 1));
    HintDetail first = resource.getHint(hintOf(a).getId());
    assertThat(first.hint().state()).isEqualTo(SecurityActionHintState.READY);
    assertThat(first.drafts()).isEmpty();
    assertThat(first.splitDrafts()).singleElement().satisfies(draft -> {
      assertThat(draft.splitDate()).isEqualTo(STEP_1);
      assertThat(draft.fromFactor()).isEqualTo(1);
      assertThat(draft.toFactor()).isEqualTo(4);
    });

    ((User) SecurityContextHolder.getContext().getAuthentication().getDetails())
        .setRoles(List.of(roles.findByRolename(Role.ROLE_ADMIN)));
    var request = new SecuritysplitDeleteAndCreateMultiple();
    request.idSecuritycurrency = a.getId();
    request.setSecuritysplitsRead(new Securitysplit[0]);
    Securitysplit entered = new Securitysplit(a.getId(), STEP_1, 1, 4, CreateType.ADD_MODIFIED_USER);
    entered.setCreateModifyTime(SecurityActionHintService.now());
    request.setSecuritysplits(new Securitysplit[] { entered });
    Securitysplit meanwhile = new Securitysplit(a.getId(), STEP_1.minusYears(2), 1, 2, CreateType.CONNECTOR_CREATED);
    meanwhile.setCreateModifyTime(SecurityActionHintService.now());
    splits.save(meanwhile);
    assertConflict(() -> splits.deleteAndCreateMultiple(request));
    assertThat(splits.findByIdSecuritycurrencyOrderBySplitDateAsc(a.getId())).singleElement()
        .satisfies(stored -> assertThat(stored.getSplitDate()).isEqualTo(STEP_1.minusYears(2)));

    request.setSecuritysplitsRead(new Securitysplit[] { meanwhile });
    request.setSecuritysplits(new Securitysplit[] { meanwhile, entered });
    splits.deleteAndCreateMultiple(request);
    HintDetail second = resource.getHint(hintOf(a).getId());
    assertThat(second.hint().state()).isEqualTo(SecurityActionHintState.READY);
    assertThat(second.splitDrafts()).isEmpty();
    assertThat(second.drafts()).singleElement().satisfies(draft -> assertThat(draft.isinNew()).isEqualTo(b.getIsin()));
  }

  @Test
  @DisplayName("The work list offers no split for an instrument that cannot have one")
  void noSplitForABond() {
    propose(a, step(SecurityActionStepEvent.SPLIT, STEP_1, a, null, null, 1, 4, null));
    change(a,
        security -> security.setAssetClass(em.createQuery("""
            SELECT a FROM Assetclass a WHERE a.categoryType = :type AND a.specialInvestmentInstrument = :instrument
            """, Assetclass.class).setParameter("type", AssetclassType.FIXED_INCOME.getValue())
            .setParameter("instrument", SpecialInvestmentInstruments.DIRECT_INVESTMENT.getValue()).setMaxResults(1)
            .getSingleResult()));
    hintService.refresh(List.of(a.getId()));
    HintDetail detail = resource.getHint(hintOf(a).getId());
    assertThat(detail.hint().state()).isEqualTo(SecurityActionHintState.NEEDS_INPUT);
    assertThat(detail.questions()).containsExactly(SecurityActionQuestion.SPLIT_NOT_POSSIBLE);
    assertThat(detail.splitDrafts()).isEmpty();
    assertThat(detail.drafts()).isEmpty();
  }

  @Test
  @DisplayName("A stored question GT no longer knows does not cost the proposal")
  void proposalWithARemovedQuestionStaysReadable() {
    propose(a, step(SecurityActionStepEvent.SPLIT, STEP_1, a, null, null, 1, 4, null));
    String stored = hintOf(a).getResultJson();
    jdbc.update("UPDATE security_action_hint SET state = ?, result_json = ? WHERE id_securitycurrency = ?",
        SecurityActionHintState.NEEDS_INPUT.getValue(),
        stored.replace("\"questions\":[]", "\"questions\":[\"NO_FORM\",\"GAP\"]"), a.getId());
    assertThat(hintOf(a).getResultJson()).contains("NO_FORM");
    SecurityActionProposal read = hintService.readProposal(hintOf(a));
    assertThat(read.steps()).hasSize(1);
    assertThat(read.questions()).containsExactly(SecurityActionQuestion.GAP);
    hintService.refresh(List.of(a.getId()));
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.READY);
    assertThat(hintOf(a).getResultJson()).doesNotContain("NO_FORM");
  }

  @Test
  @DisplayName("Recorded actions and stored splits settle a step, other terms of the same day do not")
  void comparesWithWhatIsRecorded() {
    Securitysplit split = new Securitysplit(a.getId(), STEP_1.plusDays(2), 1, 4, CreateType.CONNECTOR_CREATED);
    split.setCreateModifyTime(SecurityActionHintService.now());
    splits.save(split);
    assertThat(evaluate(null, step(SecurityActionStepEvent.SPLIT, STEP_1, a, null, null, 1, 4, null)).state())
        .isEqualTo(SecurityActionHintState.RECORDED);
    assertThat(evaluate(null, step(SecurityActionStepEvent.SPLIT, STEP_1, a, null, null, 1, 4, null),
        step(SecurityActionStepEvent.SPLIT, STEP_1, a, null, null, 1, 3, null)).state())
            .as("storing one variant decides against the other").isEqualTo(SecurityActionHintState.RECORDED);
    assertThat(evaluate(null, step(SecurityActionStepEvent.SPLIT, STEP_1.plusDays(2), a, null, null, 1, 3, null)))
        .as("a stored split of the day is not offered to be replaced").satisfies(evaluation -> {
          assertThat(evaluation.questions()).containsExactly(SecurityActionQuestion.RECORDED_DIFFERENTLY);
          assertThat(evaluation.next()).isEmpty();
        });

    SecurityActionStep recorded = step(SecurityActionStepEvent.MERGER, STEP_2, a, null, null, null, null, 12.5);
    jdbc.update("""
        INSERT INTO security_action (id_security_old, isin_old, action_type, action_date, cash_amount, created_by,
          creation_time, affected_count, applied_count) VALUES (?, ?, 2, ?, 12.5, 0, NOW(), 0, 0)""", a.getId(),
        a.getIsin(), STEP_2);
    assertThat(chain.recordedSteps(a)).as("the action type of a merger").singleElement()
        .satisfies(own -> assertThat(own.key()).isEqualTo(recorded.key()));
    assertThat(evaluate(null, recorded).state()).isEqualTo(SecurityActionHintState.RECORDED);
    assertThat(questions(null, step(SecurityActionStepEvent.MERGER, STEP_2, a, null, null, null, null, 13.0)))
        .containsExactly(SecurityActionQuestion.RECORDED_DIFFERENTLY);
  }

  private Set<SecurityActionQuestion> questions(String target, SecurityActionStep... steps) {
    return evaluate(target, steps).questions();
  }

  private SecurityActionChainService.Evaluation evaluate(String target, SecurityActionStep... steps) {
    SecurityActionHint hint = new SecurityActionHint(a, SecurityActionHintService.now());
    hint.setIsinTarget(target);
    return chain.evaluate(hint, a, SecurityActionProposal.EMPTY.withSteps(List.of(steps)), LocalDate.now());
  }

  private void report(Security from, Security to, byte source, LocalDateTime startedAt) {
    hintService.reportRedirect(from, new IsinRedirectException("moved", from.getIsin(), to.getIsin(), 301), source,
        startedAt);
  }

  /** Stores the steps as a peer states them; the state of the case follows from the evaluation. */
  private void propose(Security security, SecurityActionStep... steps) {
    peers(security, answer("one.example", List.of(security), steps));
  }

  private void peers(Security security, PeerAnswer... answers) {
    hintService.takeOverPeerSteps(security.getId(), List.of(answers));
  }

  private static PeerAnswer answer(String domain, List<Security> asked, SecurityActionStep... steps) {
    return new PeerAnswer(domain, Set.copyOf(asked.stream().map(Security::getIsin).toList()), List.of(steps));
  }

  private static void assertConflict(org.assertj.core.api.ThrowableAssert.ThrowingCallable request) {
    assertThatThrownBy(request).isInstanceOfSatisfying(ResponseStatusException.class,
        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
  }
}
