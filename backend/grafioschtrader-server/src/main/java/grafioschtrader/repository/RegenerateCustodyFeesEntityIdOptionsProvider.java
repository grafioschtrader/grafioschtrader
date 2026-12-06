package grafioschtrader.repository;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import grafiosch.dto.TaskDataChangeFormConstraints;
import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.repository.EntityIdOptionsProvider;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.service.CustodyFeeEngine;
import grafioschtrader.service.FeeModelResolver;
import grafioschtrader.task.exec.unofficial.UnofficialTaskScope;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Supplies the selectable securities accounts for the unofficial task
 * {@link TaskTypeExtended#UNOFFICIAL_REGENERATE_CUSTODY_FEES}, so the administrator picks an account by name instead of
 * typing its ID. Only the accounts of the tenants admitted by {@link UnofficialTaskScope} are offered, and of those
 * only accounts whose resolved fee model contains a custody section, because the task refuses every other account. The
 * label starts with the e-mail address that admitted the tenant, so accounts of several configured users stay
 * distinguishable.
 */
@Component
@ConditionalOnExpression(UnofficialTaskScope.ENABLED_EXPRESSION)
public class RegenerateCustodyFeesEntityIdOptionsProvider implements EntityIdOptionsProvider {

  private final SecurityaccountJpaRepository securityaccountJpaRepository;
  private final UnofficialTaskScope unofficialTaskScope;

  public RegenerateCustodyFeesEntityIdOptionsProvider(SecurityaccountJpaRepository securityaccountJpaRepository,
      UnofficialTaskScope unofficialTaskScope) {
    this.securityaccountJpaRepository = securityaccountJpaRepository;
    this.unofficialTaskScope = unofficialTaskScope;
  }

  @Override
  public void addEntityIdOptions(TaskDataChangeFormConstraints constraints) {
    Map<Integer, String> emailByTenant = unofficialTaskScope.tenants();
    List<ValueKeyHtmlSelectOptions> options = emailByTenant.isEmpty() ? List.of()
        : securityaccountJpaRepository.findForCustodyByIdTenantIn(List.copyOf(emailByTenant.keySet())).stream()
            .filter(RegenerateCustodyFeesEntityIdOptionsProvider::hasCustody)
            .map(a -> new ValueKeyHtmlSelectOptions(String.valueOf(a.getId()),
                emailByTenant.get(a.getIdTenant()) + " – " + a.getPortfolio().getName() + " – " + a.getName()))
            .sorted(Comparator.comparing(o -> o.value)).toList();
    constraints.putTaskOptions(TaskTypeExtended.UNOFFICIAL_REGENERATE_CUSTODY_FEES,
        Securityaccount.class.getSimpleName(), options);
  }

  /** An account whose fee model cannot be read is left out; the task would refuse it with the parse error. */
  private static boolean hasCustody(Securityaccount account) {
    try {
      return CustodyFeeEngine.parse(FeeModelResolver.resolve(account).commissionYaml()) != null;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }
}
