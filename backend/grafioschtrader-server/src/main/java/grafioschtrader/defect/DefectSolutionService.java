package grafioschtrader.defect;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.defect.EndEvaluation.StatedEnd;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.gtnet.PeerListing;
import grafioschtrader.repository.SecurityActionHintJpaRepository;
import grafioschtrader.service.SecurityActionChainService.Evaluation;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.SecurityActionHintState;

/**
 * Finds what repairs a defective security other than a new connector: a security action that is still missing here, or
 * its end. Both concern all tenants, so only an administrator gets them.
 */
@Service
@Transactional(readOnly = true)
class DefectSolutionService {

  private final SecurityActionHintJpaRepository hints;
  private final SecurityActionHintService hintService;
  private final DefectSuggestionService suggestionService;
  private final SecurityEndService securityEndService;

  DefectSolutionService(SecurityActionHintJpaRepository hints, SecurityActionHintService hintService,
      DefectSuggestionService suggestionService, SecurityEndService securityEndService) {
    this.hints = hints;
    this.hintService = hintService;
    this.suggestionService = suggestionService;
    this.securityEndService = securityEndService;
  }

  /**
   * The missing security actions the open hints of the securities report.
   *
   * @param securities the defective securities
   * @return by security the kind SECURITY_ACTION when the next step can be taken over, otherwise HINT
   */
  Map<Integer, DefectSolution> missingActions(Collection<Security> securities) {
    if (securities.isEmpty()) {
      return Map.of();
    }
    Map<Integer, Security> byId = new HashMap<>();
    securities.forEach(security -> byId.put(security.getIdSecuritycurrency(), security));
    Map<Integer, DefectSolution> result = new HashMap<>();
    for (SecurityActionHint hint : hints.findByIdSecuritycurrencyIn(byId.keySet())) {
      if (!hint.getState().isUnsettled()) {
        continue;
      }
      Evaluation evaluation = hintService.evaluate(hint, byId.get(hint.getIdSecuritycurrency()));
      if (evaluation.state().isUnsettled()) {
        SecurityActionStep next = evaluation.next().isEmpty() ? null : evaluation.next().getFirst();
        result.put(hint.getIdSecuritycurrency(),
            new DefectSolution(
                evaluation.state() == SecurityActionHintState.READY ? DefectSolutionKind.SECURITY_ACTION
                    : DefectSolutionKind.HINT,
                next == null ? null : next.event(), next == null ? null : next.actionDate()));
      }
    }
    return result;
  }

  /**
   * The ends of the securities whose recorded security action has replaced them or that other instances have ended. A
   * security somebody still holds never ends, and neither does one with a hint whose terms are known: its security
   * action comes first.
   *
   * @param securities the defective securities
   * @param results    what the last search found, by security
   * @param missing    the missing security actions of these securities
   * @return the possible ends by security, without the securities that have none
   */
  Map<Integer, List<EndOption>> ends(Collection<Security> securities, Map<Integer, ConnectorProposalResult> results,
      Map<Integer, DefectSolution> missing) {
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    Map<Integer, LocalDate> replacedOn = suggestionService
        .replacementDates(securities.stream().map(Security::getIdSecuritycurrency).toList(), today);
    Map<Integer, List<EndOption>> result = new HashMap<>();
    for (Security security : securities) {
      Integer id = security.getIdSecuritycurrency();
      ConnectorProposalResult search = results.get(id);
      DefectSolution action = missing.get(id);
      LocalDate replaced = replacedOn.get(id);
      List<PeerListing> peers = search == null ? null : search.peers();
      List<StatedEnd> stated = replaced != null ? List.of(new StatedEnd(replaced, List.of()))
          : EndEvaluation.statedBy(peers, today);
      if (stated.isEmpty() || action != null && action.event() != null || securityEndService.isNeeded(id, today)) {
        continue;
      }
      List<EndOption> options = EndEvaluation.evaluate(stated, replaced != null,
          eventDate -> securityEndService.endDate(security, eventDate, today), peers,
          search == null ? null : search.history(), action != null);
      if (!options.isEmpty()) {
        result.put(id, options);
      }
    }
    return result;
  }
}
