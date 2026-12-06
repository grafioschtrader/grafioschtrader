package grafioschtrader.task.exec.unofficial;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import grafiosch.entities.User;
import grafiosch.repository.UserJpaRepository;

/**
 * Switch and scope of the unofficial administrator tasks (task types 70 to 79). The property {@value #PROPERTY} lists
 * the e-mail addresses of the users whose tenants these tasks may change. When the property is empty or absent, this
 * bean and every unofficial task and option provider are not created, so no administrator sees the tasks. When it is
 * set, the tasks offer and accept only data of those tenants, which keeps a demo tenant from being confused with the
 * tenant of a real user.
 *
 * <p>
 * The addresses are resolved on every call, so a user registered after the start is found without a restart. An address
 * without a user is ignored and logged.
 * </p>
 */
@Component
@ConditionalOnExpression(UnofficialTaskScope.ENABLED_EXPRESSION)
public class UnofficialTaskScope {

  private static final Logger log = LoggerFactory.getLogger(UnofficialTaskScope.class);

  /** Comma-separated e-mail addresses of the users whose tenants the unofficial tasks may change. */
  public static final String PROPERTY = "gt.unofficial.tasks.users";

  /** True when {@value #PROPERTY} holds at least one character besides blanks and commas. */
  public static final String ENABLED_EXPRESSION = "!'${" + PROPERTY + ":}'.replace(',', '').isBlank()";

  private final UserJpaRepository userJpaRepository;
  private final String[] emails;

  public UnofficialTaskScope(UserJpaRepository userJpaRepository, @Value("${" + PROPERTY + ":}") String users) {
    this.userJpaRepository = userJpaRepository;
    this.emails = Arrays.stream(users.split(",")).map(String::trim).filter(e -> !e.isEmpty()).toArray(String[]::new);
  }

  /**
   * The tenants the unofficial tasks may change, each with the e-mail address that admitted it.
   *
   * @return tenant ID to e-mail address, in the order of the property
   */
  public Map<Integer, String> tenants() {
    Map<Integer, String> tenants = new LinkedHashMap<>();
    for (String email : emails) {
      Optional<User> user = userJpaRepository.findByEmail(email);
      if (user.isPresent() && user.get().getIdTenant() != null) {
        tenants.putIfAbsent(user.get().getIdTenant(), email);
      } else {
        log.warn("{} names {}, but no user with a tenant has this address", PROPERTY, email);
      }
    }
    return tenants;
  }

  /**
   * Whether the unofficial tasks may change data of the tenant.
   *
   * @param idTenant the tenant to check
   * @return true when the tenant belongs to one of the configured users
   */
  public boolean allows(Integer idTenant) {
    return idTenant != null && tenants().containsKey(idTenant);
  }
}
