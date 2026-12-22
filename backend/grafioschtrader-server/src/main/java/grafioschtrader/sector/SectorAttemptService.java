package grafioschtrader.sector;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.connector.sector.AggregatedContent;
import grafioschtrader.connector.sector.CommodityContent;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.defect.DefectField;
import grafioschtrader.defect.SecuritycurrencyDefectService;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorAttempt;
import grafioschtrader.entities.SecuritySectorAttempt.SecuritySectorAttemptKey;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.repository.SecuritySectorAttemptJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import tools.jackson.databind.ObjectMapper;

/** Records diagnostics independently per dataset while preserving the last successful composition on failure. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
class SectorAttemptService {

  record Fetch(SectorSource source, String dataset, LocalDateTime time, CompositionAnswer answer) {
  }

  record Attempt(Fetch fetch, SectorCalculation calculation) {
    boolean finalFailure() {
      return switch (calculation.outcome()) {
      case NOT_FOUND, REFUSED, INVALID -> true;
      default -> false;
      };
    }
  }

  private final SecuritySectorAttemptJpaRepository attempts;
  private final SecuritycurrencyDefectJpaRepository defects;
  private final SecuritycurrencyDefectService defectService;
  private final ObjectMapper mapper;

  SectorAttemptService(SecuritySectorAttemptJpaRepository attempts, SecuritycurrencyDefectJpaRepository defects,
      SecuritycurrencyDefectService defectService, ObjectMapper mapper) {
    this.attempts = attempts;
    this.defects = defects;
    this.defectService = defectService;
    this.mapper = mapper;
  }

  /** Records attempts that cannot concern the product link of a fund, such as a local or a direct profile. */
  void finish(SecuritySectorConfig current, SecuritySectorConfig requested, List<Attempt> results, int interval,
      boolean accepted) {
    finish(current, requested, results, interval, accepted, null, null);
  }

  /**
   * Records the attempts of one refresh and releases a refresh request that was answered.
   *
   * @param current   locked configuration of the security
   * @param requested configuration as read before the requests, used to tell whether the request is still the same
   * @param results   attempts of this refresh in request order
   * @param interval  refresh interval in days for an unsuccessful source
   * @param accepted  whether a composition was published
   * @param security  the fund, null when no product link can be involved
   * @param notices   receives a fund whose product link the issuer no longer knows, null to ignore it
   */
  void finish(SecuritySectorConfig current, SecuritySectorConfig requested, List<Attempt> results, int interval,
      boolean accepted, Security security, Consumer<ProductLinkNotice> notices) {
    for (Attempt attempt : lastOfEachDataset(results)) {
      save(current, attempt, interval, security, notices);
    }
    if (requested != null && (accepted || !results.isEmpty() && results.stream().allMatch(Attempt::finalFailure))
        && Objects.equals(current.getRefreshRequestedTime(), requested.getRefreshRequestedTime())) {
      current.setRefreshRequestedTime(null);
    }
  }

  /** Several GTNet peers can answer for one dataset. The row keeps the published attempt or else the last failure. */
  private static Collection<Attempt> lastOfEachDataset(List<Attempt> results) {
    Map<List<Object>, Attempt> last = new LinkedHashMap<>();
    results.forEach(result -> last.put(List.of(result.fetch().source(), result.fetch().dataset()), result));
    return last.values();
  }

  private void save(SecuritySectorConfig config, Attempt attempt, int interval, Security security,
      Consumer<ProductLinkNotice> notices) {
    Fetch fetch = attempt.fetch();
    CompositionAnswer answer = fetch.answer();
    SectorCalculation calculation = attempt.calculation();
    Integer id = config.getIdSecuritycurrency();
    var key = new SecuritySectorAttemptKey(id, fetch.source().getValue(), fetch.dataset());
    SecuritySectorAttempt previous = attempts.findById(key).orElse(null);
    var row = previous == null ? new SecuritySectorAttempt() : previous;
    boolean noticeDue = ProductLinkNotice.due(previous, fetch.source(), calculation.outcome(), answer.matchMethod(),
        config.getIdentityStamp());
    // Read before the row is overwritten, because the row is the previous attempt.
    String noticeStamp = ProductLinkNotice.noticeStamp(previous, calculation.outcome(), noticeDue,
        config.getIdentityStamp());
    row.setIdSecuritycurrency(id);
    row.setSource(fetch.source());
    row.setDataset(fetch.dataset());
    row.setIdentityStamp(config.getIdentityStamp());
    row.setAttemptTime(fetch.time());
    row.setOutcome(calculation.outcome());
    row.setHttpStatus(answer.httpStatus() == 0 ? null : (short) answer.httpStatus());
    row.setReason(answer.reason());
    row.setAsOfDate(answer.asOfDate());
    row.setUnmapped(calculation.unmapped().isEmpty() ? null : mapper.writeValueAsString(calculation.unmapped()));
    row.setUnresolved(calculation.unresolved().isEmpty() ? null : mapper.writeValueAsString(calculation.unresolved()));
    row.setRawWeights((answer.content() instanceof AggregatedContent || answer.content() instanceof CommodityContent)
        && fetch.source() != SectorSource.DERIVED ? mapper.writeValueAsString(answer.content()) : null);
    row.setRetryCount(calculation.outcome() == SectorOutcome.TRANSIENT_FAILURE
        ? (byte) Math.min(Byte.MAX_VALUE, row.getRetryCount() + 1)
        : 0);
    row.setNextDue(nextDue(fetch, calculation.outcome(), interval));
    row.setLinkNoticeStamp(noticeStamp);
    attempts.save(row);
    if (security != null) {
      applyProductLinkDefect(security, fetch, calculation.outcome(), noticeDue, notices);
    }
  }

  /** The offers of the GTNet peers are new with every load, and a failure of one peer must not block another one. */
  private static LocalDate nextDue(Fetch fetch, SectorOutcome outcome, int interval) {
    if (fetch.source() == SectorSource.GTNET) {
      return null;
    }
    return switch (outcome) {
    case TRANSIENT_FAILURE -> fetch.time().toLocalDate();
    case NOT_FOUND, REFUSED, INVALID -> fetch.time().toLocalDate().plusDays(interval);
    default -> null;
    };
  }

  /**
   * A product link the issuer no longer knows is reported to the creator and recorded as an instrument defect. A usable
   * answer of an issuer through the link clears the defect again, also when the issuer restores its page.
   */
  private void applyProductLinkDefect(Security security, Fetch fetch, SectorOutcome outcome, boolean noticeDue,
      Consumer<ProductLinkNotice> notices) {
    Integer id = security.getIdSecuritycurrency();
    String link = security.getProductLink();
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    if (noticeDue && link != null && !link.isBlank() && security.getActiveToDate() != null
        && !security.getActiveToDate().isBefore(today)) {
      defects.recordDefect(id, DefectField.PRODUCT_LINK.getColumn(), link.strip(), null);
      if (notices != null) {
        notices.accept(new ProductLinkNotice(id, security.getCreatedBy(), security.getName(), security.getIsin(),
            link.strip(), fetch.source(), fetch.answer().reason()));
      }
    } else if (ProductLinkNotice.linkConfirmed(fetch.source(), outcome, fetch.answer().matchMethod())) {
      defectService.clear(id, DefectField.PRODUCT_LINK);
    }
  }
}
