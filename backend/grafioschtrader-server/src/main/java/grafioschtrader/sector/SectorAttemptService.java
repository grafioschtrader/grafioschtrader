package grafioschtrader.sector;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.connector.sector.AggregatedContent;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.entities.SecuritySectorAttempt;
import grafioschtrader.entities.SecuritySectorAttempt.SecuritySectorAttemptKey;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.repository.SecuritySectorAttemptJpaRepository;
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
  private final ObjectMapper mapper;

  SectorAttemptService(SecuritySectorAttemptJpaRepository attempts, ObjectMapper mapper) {
    this.attempts = attempts;
    this.mapper = mapper;
  }

  void finish(SecuritySectorConfig current, SecuritySectorConfig requested, List<Attempt> results, int interval,
      boolean accepted) {
    for (Attempt attempt : results) {
      save(current, attempt, interval);
    }
    if (requested != null && (accepted || !results.isEmpty() && results.stream().allMatch(Attempt::finalFailure))
        && Objects.equals(current.getRefreshRequestedTime(), requested.getRefreshRequestedTime())) {
      current.setRefreshRequestedTime(null);
    }
  }

  private void save(SecuritySectorConfig config, Attempt attempt, int interval) {
    Fetch fetch = attempt.fetch();
    CompositionAnswer answer = fetch.answer();
    SectorCalculation calculation = attempt.calculation();
    Integer id = config.getIdSecuritycurrency();
    var key = new SecuritySectorAttemptKey(id, fetch.source().getValue(), fetch.dataset());
    var row = attempts.findById(key).orElseGet(SecuritySectorAttempt::new);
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
    row.setRawWeights(answer.content() instanceof AggregatedContent aggregate && fetch.source() != SectorSource.DERIVED
        ? mapper.writeValueAsString(aggregate)
        : null);
    row.setRetryCount(calculation.outcome() == SectorOutcome.TRANSIENT_FAILURE
        ? (byte) Math.min(Byte.MAX_VALUE, row.getRetryCount() + 1)
        : 0);
    row.setNextDue(switch (calculation.outcome()) {
    case TRANSIENT_FAILURE -> fetch.time().toLocalDate();
    case NOT_FOUND, REFUSED, INVALID -> fetch.time().toLocalDate().plusDays(interval);
    default -> null;
    });
    attempts.save(row);
  }
}
