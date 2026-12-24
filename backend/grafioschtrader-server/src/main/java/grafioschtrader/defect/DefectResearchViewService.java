package grafioschtrader.defect;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.User;
import grafioschtrader.defect.DefectResearchDetail.TakeOver;
import grafioschtrader.dto.DefectResearchResult;
import grafioschtrader.dto.DefectResearchResult.Event;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.SecurityActionHintJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectResearchJpaRepository;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.SecurityActionStepEvent;

/**
 * Describes the stored research of a security for the administrator. What can be taken over is decided on every call,
 * because prices, bookings and hints change after the research.
 */
@Service
@Transactional(readOnly = true)
public class DefectResearchViewService {

  private final SecuritycurrencyDefectService defectService;
  private final SecurityEndService securityEndService;
  private final SecurityActionHintJpaRepository hints;
  private final SecurityActionHintService hintService;
  private final SecuritycurrencyDefectResearchJpaRepository results;
  private final DefectResearchService researchService;

  public DefectResearchViewService(SecuritycurrencyDefectService defectService, SecurityEndService securityEndService,
      SecurityActionHintJpaRepository hints, SecurityActionHintService hintService,
      SecuritycurrencyDefectResearchJpaRepository results, DefectResearchService researchService) {
    this.defectService = defectService;
    this.securityEndService = securityEndService;
    this.hints = hints;
    this.hintService = hintService;
    this.results = results;
    this.researchService = researchService;
  }

  /**
   * Reads the result of a security with the take-over of each event.
   *
   * @param idSecuritycurrency the security
   * @param user               the administrator
   * @return the result, empty when there is none
   * @throws SecurityException when the instrument does not exist or is a private security of another tenant
   */
  public Optional<DefectResearchDetail> detail(Integer idSecuritycurrency, User user) {
    return defectService.loadVisibleInstrument(user, idSecuritycurrency) instanceof Security security
        ? results.findByIdSecuritycurrency(idSecuritycurrency).map(researchService::readResult).map(
            result -> toDetail(user, security, result))
        : Optional.empty();
  }

  private DefectResearchDetail toDetail(User user, Security security, DefectResearchResult result) {
    List<Event> events = result.finding() == null ? List.of() : result.finding().events();
    List<TakeOver> takeOvers = List.of();
    if (!events.isEmpty()) {
      DefectTakeOverRules rules = rules(user, security);
      takeOvers = events.stream().map(event -> rules.of(event, events)).toList();
    }
    return new DefectResearchDetail(security.getStockexchange().getName(), security.getCurrency(), result.finding(),
        takeOvers, result.unclear());
  }

  private DefectTakeOverRules rules(User user, Security security) {
    Integer id = security.getIdSecuritycurrency();
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    boolean historyDefect = defectService.defectFields(user, id).contains(DefectField.ID_CONNECTOR_HISTORY);
    boolean openSuccession = hints.findByIdSecuritycurrencyIn(List.of(id)).stream()
        .filter(hint -> hint.getState().isUnsettled()).flatMap(hint -> hintService.readProposal(hint).steps().stream())
        .anyMatch(step -> step.event() == SecurityActionStepEvent.MERGER
            || step.event() == SecurityActionStepEvent.ISIN_CHANGE);
    return new DefectTakeOverRules(today, securityEndService.lastDeliveredPrice(id).orElse(null), historyDefect,
        securityEndService.isNeeded(id, today), openSuccession,
        date -> securityEndService.endDate(security, date, today).orElse(null));
  }
}
