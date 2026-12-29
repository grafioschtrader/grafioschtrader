package grafioschtrader.gtnet;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import grafiosch.gnet.dataset.GNetDataset;
import grafiosch.gnet.dataset.GNetDatasetAnswer;
import grafiosch.gnet.dataset.IGNetDatasetProvider;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.dto.SecurityActionStep.GermanTax;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1.Action;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1.Allotment;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1.Answer;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1.Query;
import grafioschtrader.gtnet.model.SecurityActionGtnetDTO;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.service.SecurityActionChainService;
import grafioschtrader.types.SecurityActionType;

/**
 * Answers peers that ask for the security actions of an ISIN. One query returns the whole chain, so that a peer does
 * not have to ask once per successor. Nothing that names a private security leaves the instance, and an administrator's
 * note is never part of the answer.
 */
@Component
public class SecurityActionDatasetProvider implements IGNetDatasetProvider<Query, Answer> {

  private static final int MAX_CHAIN_LENGTH = 10;

  private final SecurityJpaRepository securities;
  private final SecurityActionJpaRepository actions;
  private final SecurityActionChainService chain;

  public SecurityActionDatasetProvider(SecurityJpaRepository securities, SecurityActionJpaRepository actions,
      SecurityActionChainService chain) {
    this.securities = securities;
    this.actions = actions;
    this.chain = chain;
  }

  @Override
  public GNetDataset<Query, Answer> dataset() {
    return SecurityActionDatasetV1.DATASET;
  }

  @Override
  public int entryCount(Query query) {
    return query.isins().size();
  }

  @Override
  public GNetDatasetAnswer<Answer> answer(Query query) {
    Map<Integer, Action> found = new LinkedHashMap<>();
    int isinsWithActions = 0;
    for (String isin : new LinkedHashSet<>(query.isins())) {
      Map<Integer, Action> ofIsin = new LinkedHashMap<>();
      securities.findByIsin(isin).stream().filter(SecurityActionDatasetProvider::isPublic)
          .forEach(security -> collectChain(security, ofIsin));
      isinsWithActions += ofIsin.isEmpty() ? 0 : 1;
      found.putAll(ofIsin);
    }
    return new GNetDatasetAnswer<>(new Answer(List.copyOf(found.values())), isinsWithActions, found.size());
  }

  private void collectChain(Security start, Map<Integer, Action> found) {
    Deque<Security> open = new ArrayDeque<>(List.of(start));
    Set<Integer> visited = new HashSet<>();
    while (!open.isEmpty() && visited.size() < MAX_CHAIN_LENGTH) {
      Security old = open.poll();
      if (!visited.add(old.getIdSecuritycurrency())) {
        continue;
      }
      for (SecurityAction action : actions
          .findBySecurityOld_IdSecuritycurrencyInOrderByActionDateAsc(List.of(old.getIdSecuritycurrency()))) {
        if (found.size() >= SecurityActionDatasetV1.MAX_ACTIONS_PER_ISIN) {
          return;
        }
        if (isPublic(action.getSecurityOld()) && SecurityActionGtnetDTO.isShareable(action)
            && action.getAllotments().size() <= SecurityActionDatasetV1.MAX_ALLOTMENTS) {
          found.put(action.getIdSecurityAction(), toWire(chain.toStep(action)));
          if (action.getActionType() != SecurityActionType.SPIN_OFF && action.getSecurityNew() != null) {
            open.add(action.getSecurityNew());
          }
        }
      }
    }
  }

  private static boolean isPublic(Security security) {
    return security.getIdTenantPrivate() == null;
  }

  private static Action toWire(SecurityActionStep step) {
    return new Action(step.event().name(), step.actionDate(), step.isinOld(), step.currencyOld(), step.isinNew(),
        step.currencyNew(), step.fromFactor(), step.toFactor(), step.fractionPrice(), step.cashAmount(),
        step.allotments().isEmpty() ? null
            : step.allotments().stream().map(SecurityActionDatasetProvider::toWire).toList());
  }

  private static Allotment toWire(SecurityActionStep.Allotment allotment) {
    GermanTax tax = allotment.agreedTax();
    return new Allotment(allotment.isinNew(), allotment.currencyNew(), allotment.fromFactor(), allotment.toFactor(),
        allotment.costAllocation(), tax == null ? null : tax.treatment().name(),
        tax == null ? null : tax.costAllocation());
  }
}
