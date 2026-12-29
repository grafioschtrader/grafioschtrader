package grafioschtrader.service;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import grafiosch.repository.UserJpaRepository;
import grafiosch.service.SendMailInternalExternalService;

/**
 * Tells the concerned tenants by internal message about recorded security actions. A single recording sends its message
 * at once; a run that records several steps collects them and sends every tenant one message at its end.
 */
@Component
public class SecurityActionNotifier {
  private static final Logger log = LoggerFactory.getLogger(SecurityActionNotifier.class);

  /** Widths of the columns of an internal message. */
  private static final int MAX_SUBJECT = 96;
  private static final int MAX_TEXT = 4096;

  private final UserJpaRepository users;
  private final SendMailInternalExternalService mail;

  public SecurityActionNotifier(UserJpaRepository users, SendMailInternalExternalService mail) {
    this.users = users;
    this.mail = mail;
  }

  /**
   * What is told about one recorded action.
   *
   * @param subject the subject of a message about this action alone
   * @param text    the text
   * @param tenants the tenants it concerns
   */
  public record RecordedNotice(String subject, String text, Set<Integer> tenants) {
  }

  /** @return a receiver that sends the message about an action at once */
  Consumer<RecordedNotice> immediately(Integer idAdmin) {
    return notice -> send(idAdmin, List.of(notice));
  }

  /**
   * Sends every concerned tenant one message about the actions that concern it. A tenant whose message fails does not
   * keep the others from getting theirs.
   *
   * @param idAdmin the administrator who recorded the actions
   * @param notices the recorded actions in order
   */
  void send(Integer idAdmin, Collection<RecordedNotice> notices) {
    Map<Integer, List<RecordedNotice>> byTenant = new TreeMap<>(notices.stream()
        .flatMap(notice -> notice.tenants().stream()).distinct().collect(Collectors.toMap(tenant -> tenant,
            tenant -> notices.stream().filter(notice -> notice.tenants().contains(tenant)).toList())));
    byTenant.forEach((tenant, own) -> {
      String subject = own.size() == 1 ? own.getFirst().subject()
          : own.size() + " security actions: " + own.getFirst().subject();
      String text = own.stream().map(RecordedNotice::text).collect(Collectors.joining("\n"));
      try {
        users.findByIdTenant(tenant).ifPresent(
            user -> mail.sendInternalMail(idAdmin, user.getIdUser(), cut(subject, MAX_SUBJECT), cut(text, MAX_TEXT)));
      } catch (RuntimeException e) {
        log.warn("Could not notify tenant {} of recorded security actions", tenant, e);
      }
    });
  }

  private static String cut(String text, int length) {
    return text.length() <= length ? text : text.substring(0, length - 1) + "…";
  }
}
