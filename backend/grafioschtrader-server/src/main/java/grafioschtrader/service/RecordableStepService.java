package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Service;

import grafioschtrader.common.DateBusinessHelper;
import grafioschtrader.dto.SecurityActionHintDtos.Draft;
import grafioschtrader.dto.SecurityActionHintDtos.RecordableStep;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository;
import grafioschtrader.types.SecurityActionStepEvent;

/** Tells an administrator whom the steps concern that can be recorded without a form, as numbers without names. */
@Service
class RecordableStepService {

  private final SecurityJpaRepository securities;
  private final SecurityActionSupport support;
  private final SecuritycurrencyDefectJpaRepository defects;

  RecordableStepService(SecurityJpaRepository securities, SecurityActionSupport support,
      SecuritycurrencyDefectJpaRepository defects) {
    this.securities = securities;
    this.support = support;
    this.defects = defects;
  }

  /**
   * Adds the numbers to consecutive steps. Until the steps before it are recorded, a step at a successor concerns the
   * holders of its predecessors as well, whether the successor exists here already or not.
   *
   * @param start  the instrument of the case
   * @param steps  its consecutive steps
   * @param drafts the values of each of these steps
   * @return the steps with their numbers
   */
  List<RecordableStep> describe(Security start, List<SecurityActionStep> steps, List<Draft> drafts) {
    List<Integer> reached = new ArrayList<>(List.of(start.getIdSecuritycurrency()));
    List<RecordableStep> described = new ArrayList<>();
    Security old = start;
    for (int i = 0; i < steps.size(); i++) {
      SecurityActionStep step = steps.get(i);
      if (i > 0 && steps.get(i - 1).leadsToSuccessor()) {
        old = securities.findByIsinAndCurrency(step.isinOld(), step.currencyOld());
        if (old != null) {
          reached.add(old.getIdSecuritycurrency());
        }
      }
      described.add(describe(old, reached, step, drafts.get(i), old != start));
    }
    return described;
  }

  private RecordableStep describe(Security old, List<Integer> reached, SecurityActionStep step, Draft draft,
      boolean provisional) {
    LocalDate date = step.actionDate();
    boolean isIsinChange = step.event() == SecurityActionStepEvent.ISIN_CHANGE;
    Set<Integer> holders = new HashSet<>();
    Set<Integer> concerned = new HashSet<>();
    for (Integer id : reached) {
      holders.addAll(support.affectedTenants(id, date));
      if (isIsinChange) {
        concerned.addAll(support.tenantsOfIsinChange(id, date));
      }
    }
    boolean ends = old != null && step.event() != SecurityActionStepEvent.SPIN_OFF && holders.isEmpty()
        && concerned.isEmpty();
    return new RecordableStep(draft, step.isinOld(), step.currencyOld(), holders.size(),
        isIsinChange ? concerned.size() : null, provisional, ends ? deliveredAfter(old, date) : null);
  }

  private LocalDate deliveredAfter(Security security, LocalDate date) {
    return defects.findLastConnectorHistoryDates(List.of(security.getIdSecuritycurrency())).stream()
        .map(row -> DateBusinessHelper.toLocalDate(row[1])).filter(Objects::nonNull).filter(day -> day.isAfter(date))
        .findFirst().orElse(null);
  }
}
