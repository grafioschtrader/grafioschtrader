package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import grafioschtrader.connector.securitysearch.IVenueQuoteProvider;
import grafioschtrader.connector.securitysearch.VenueQuote;
import grafioschtrader.connector.securitysearch.VenueQuoteResult;
import grafioschtrader.defect.TradingVenueService;
import grafioschtrader.dto.OtherListing;
import grafioschtrader.dto.RecordedSplit;
import grafioschtrader.dto.SecurityActionHintDtos.HintDecision;
import grafioschtrader.dto.SecurityActionHintDtos.HintSource;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.StockexchangeJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.SecurityActionHintReason;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecuritySearchStatus;

@GTIntegrationTestContext
class ReverseSplitHintIntegrationTest extends SecurityActionHintTestBase {
  private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);
  private static final LocalDate SPLIT = TODAY.minusDays(20);

  @Autowired
  private SecurityActionChainService chain;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private SecuritysplitJpaRepository splits;
  @Autowired
  private StockexchangeJpaRepository stockexchanges;

  /** What the data provider answers; the tests replace it. */
  private VenueQuoteResult answer = answer(SecuritySearchStatus.NO_MATCH, null, null);

  @BeforeEach
  void addedLongAgo() {
    List.of(a, b, c, d).forEach(security -> setCreated(security, SPLIT.minusYears(1)));
  }

  @Test
  @DisplayName("Only a security that GT had before a reverse split and that nothing has replaced is a candidate")
  void candidates() {
    saveSplit(a, SPLIT, 10, 1);
    saveSplit(b, SPLIT, 1, 10);
    saveSplit(c, TODAY.minusDays(3), 10, 1);
    saveSplit(d, SPLIT, 10, 1);
    setCreated(d, SPLIT.plusDays(1));
    assertThat(candidate(a)).isTrue();
    assertThat(candidate(b)).as("a split that brings more units").isFalse();
    assertThat(candidate(c)).as("too early for the data providers").isFalse();
    assertThat(candidate(d)).as("added with the present ISIN").isFalse();

    jdbc.update("UPDATE security SET active_to_date = ? WHERE id_securitycurrency = ?", SPLIT.plusDays(5), a.getId());
    assertThat(candidate(a)).as("ended and never booked").isFalse();
    jdbc.update("UPDATE security SET active_to_date = ? WHERE id_securitycurrency = ?", TODAY.plusYears(9), a.getId());

    record(a, b, SPLIT, 10, 1);
    assertThat(candidate(a)).as("the ISIN change is recorded").isFalse();
    saveSplit(b, SPLIT.minusDays(1), 10, 1);
    assertThat(candidate(b)).as("the successor of this change").isFalse();
  }

  @Test
  @DisplayName("The case names the ISIN of the data provider, shows the split and leaves the cause research open")
  void opensACase() {
    saveSplit(a, SPLIT, 10, 1);
    answer = answer(SecuritySearchStatus.NO_MATCH, b.getIsin(), null);
    check(a);
    SecurityActionHint hint = hintOf(a);
    assertThat(hint.getState()).isEqualTo(SecurityActionHintState.OPEN);
    assertThat(hint.getIsinTarget()).isEqualTo(b.getIsin());
    assertThat(hint.isOnlyReverseSplit()).isTrue();
    assertThat(candidate(a)).as("has a case").isFalse();

    var detail = resource.getHint(hint.getId());
    assertThat(detail.hint().sources()).containsExactly(HintSource.HINT_REVERSE_SPLIT);
    assertThat(detail.reverseSplit()).isEqualTo(new RecordedSplit(SPLIT, 10, 1));

    record(a, b, SPLIT, 10, 1);
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.RECORDED);
  }

  @Test
  @DisplayName("A price under the old ISIN after the split speaks against a case, in whatever currency")
  void stillQuoted() {
    saveSplit(a, SPLIT, 10, 1);
    answer = answer(SecuritySearchStatus.OK, null, SPLIT.plusDays(4));
    check(a);
    assertThat(hintOf(a)).isNull();

    answer = answer(SecuritySearchStatus.OK, null, SPLIT.plusDays(1));
    check(a);
    assertThat(hintOf(a)).as("an exchange that lagged behind").isNotNull();
  }

  @Test
  @DisplayName("A provider that does not answer delays the case of a recent split only")
  void providerFails() {
    answer = answer(SecuritySearchStatus.PROVIDER_ERROR, null, null);
    saveSplit(a, SPLIT, 10, 1);
    check(a);
    assertThat(hintOf(a)).isNull();

    saveSplit(b, TODAY.minusDays(60), 10, 1);
    check(b);
    assertThat(hintOf(b).getIsinTarget()).isNull();
  }

  @Test
  @DisplayName("A dismissed case stays dismissed until another reverse split follows")
  void dismissedUntilTheNextSplit() {
    saveSplit(a, SPLIT.minusDays(40), 10, 1);
    check(a);
    SecurityActionHint hint = hintOf(a);
    resource.decideHint(hint.getId(),
        new HintDecision(hint.getRevision(), SecurityActionHintReason.NO_SECURITY_ACTION));
    jdbc.update("UPDATE security_action_hint SET decided_at = ? WHERE id_securitycurrency = ?",
        SPLIT.minusDays(10).atStartOfDay(), a.getId());
    assertThat(candidate(a)).isFalse();

    saveSplit(a, SPLIT, 5, 1);
    assertThat(candidate(a)).isTrue();
    check(a);
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.OPEN);
    assertThat(hintOf(a).getReason()).isNull();
    assertThat(resource.getHint(hint.getId()).reverseSplit()).isEqualTo(new RecordedSplit(SPLIT, 5, 1));
  }

  private boolean candidate(Security security) {
    return hints.findReverseSplitIds(TODAY, TODAY.minusDays(ReverseSplitHintService.SETTLING_DAYS))
        .contains(security.getId());
  }

  /** Checks one security only, because the test database holds others with a reverse split. */
  private void check(Security security) {
    IVenueQuoteProvider provider = new IVenueQuoteProvider() {
      @Override
      public String getProviderId() {
        return "onvista";
      }

      @Override
      public VenueQuoteResult venueQuotes(String isin, String preferredMic) {
        return answer;
      }
    };
    new ReverseSplitHintService(hints, securities, chain, hintService,
        new TradingVenueService(null, List.of(provider), null, stockexchanges)).check(security.getId(), TODAY);
  }

  private static VenueQuoteResult answer(SecuritySearchStatus status, String otherIsin, LocalDate lastPrice) {
    return new VenueQuoteResult("onvista", status,
        lastPrice == null ? List.of() : List.of(new VenueQuote("STU", "Stuttgart", null, "EUR", lastPrice, 1.0, null)),
        otherIsin == null ? null : new OtherListing("onvista", otherIsin, null, null, null));
  }

  private void setCreated(Security security, LocalDate date) {
    jdbc.update("UPDATE securitycurrency SET creation_time = ? WHERE id_securitycurrency = ?", date.atStartOfDay(),
        security.getId());
  }

  private void saveSplit(Security security, LocalDate date, int oldUnits, int newUnits) {
    Securitysplit split = new Securitysplit(security.getId(), date, oldUnits, newUnits, CreateType.CONNECTOR_CREATED);
    split.setCreateModifyTime(LocalDateTime.now());
    splits.save(split);
  }
}
