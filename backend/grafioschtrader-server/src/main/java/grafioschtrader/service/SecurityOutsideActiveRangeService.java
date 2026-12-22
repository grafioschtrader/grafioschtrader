package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;

import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.UserJpaRepository;
import grafiosch.service.SendMailInternalExternalService;
import grafiosch.types.MessageComType;
import grafioschtrader.dto.IOutsideActiveRangeDetail;
import grafioschtrader.dto.ISecurityOutsideActiveRange;
import grafioschtrader.dto.OutsideActiveRangeDetail;
import grafioschtrader.dto.OutsideActiveRangeNotice;
import grafioschtrader.dto.OutsideActiveRangeNoticeRequest;
import grafioschtrader.dto.OutsideActiveRangeNoticeResult;
import grafioschtrader.dto.SecurityOutsideActiveRange;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.types.ActiveRangeDeviationKind;
import grafioschtrader.types.TransactionType;

/**
 * Supports the administrator in resolving securities that main tenants traded outside their active range or still hold
 * after its end. It lists the securities, the transactions and open positions of one security per client, and sends the
 * affected clients a notice with a fixed text in their own language.
 *
 * <p>
 * A row disappears once the active range of the security covers all its transactions again and no position stays open
 * after the end: the administrator widened the range after loading the missing prices from another data provider, or
 * the client corrected the transaction date or booked the redemption. The notice brings the client in where only the
 * client can act.
 * </p>
 */
@Service
public class SecurityOutsideActiveRangeService {

  private static final Logger log = LoggerFactory.getLogger(SecurityOutsideActiveRangeService.class);

  private final SecurityJpaRepository securityJpaRepository;
  private final UserJpaRepository userJpaRepository;
  private final SendMailInternalExternalService sendMailInternalExternalService;
  private final OutsideActiveRangeNoticeComposer composer;

  public SecurityOutsideActiveRangeService(SecurityJpaRepository securityJpaRepository,
      UserJpaRepository userJpaRepository, SendMailInternalExternalService sendMailInternalExternalService,
      MessageSource messageSource) {
    this.securityJpaRepository = securityJpaRepository;
    this.userJpaRepository = userJpaRepository;
    this.sendMailInternalExternalService = sendMailInternalExternalService;
    this.composer = new OutsideActiveRangeNoticeComposer(messageSource);
  }

  /**
   * Lists every security traded or still held outside its active range by a main tenant.
   *
   * @param today the client's today, the reference for an open position after the end
   * @return one row per security with its counts, ordered by security name
   */
  public List<SecurityOutsideActiveRange> getSecurities(LocalDate today) {
    Map<Integer, ISecurityOutsideActiveRange> rowMap = securityJpaRepository.getSecuritiesOutsideActiveRange(today)
        .stream().collect(Collectors.toMap(ISecurityOutsideActiveRange::getIdSecuritycurrency, Function.identity()));
    if (rowMap.isEmpty()) {
      return List.of();
    }
    return securityJpaRepository.findByIdSecuritycurrencyInOrderByName(rowMap.keySet()).stream()
        .map(security -> new SecurityOutsideActiveRange(security, rowMap.get(security.getIdSecuritycurrency())))
        .toList();
  }

  /**
   * Lists the transactions outside the active range of one security and the positions still open after its end, each
   * with the client and the nicknames of the users a notice would reach.
   *
   * @param idSecuritycurrency the security
   * @param today              the client's today, the reference for an open position after the end
   * @return the rows ordered by client name, then date; empty for an unknown security
   */
  public List<OutsideActiveRangeDetail> getDetails(Integer idSecuritycurrency, LocalDate today) {
    Security security = securityJpaRepository.findById(idSecuritycurrency).orElse(null);
    return security == null ? List.of() : getDetails(security, today);
  }

  /**
   * Returns the notice one client would receive, in the language of its first user with write access and without the
   * note of the administrator, together with the nicknames of all its recipients.
   *
   * @param idSecuritycurrency the security
   * @param idTenant           the client
   * @param today              the client's today
   * @param admin              the administrator; its language is used when the client has no user with write access
   * @return subject, text and recipients of the notice
   * @throws DataViolationException when the client has no transaction or open position outside the range
   */
  public OutsideActiveRangeNotice getNotice(Integer idSecuritycurrency, Integer idTenant, LocalDate today, User admin) {
    Security security = securityJpaRepository.findById(idSecuritycurrency).orElse(null);
    List<OutsideActiveRangeDetail> rows = security == null ? List.of()
        : getDetails(security, today).stream().filter(row -> row.idTenant.equals(idTenant)).toList();
    if (rows.isEmpty()) {
      throw notAffected();
    }
    List<User> recipients = userJpaRepository.findByIdTenantAndHomeTenantReadOnlyFalse(idTenant);
    Locale locale = Locale
        .forLanguageTag(recipients.isEmpty() ? admin.getLocaleStr() : recipients.getFirst().getLocaleStr());
    return new OutsideActiveRangeNotice(composer.subject(security, locale), composer.body(security, rows, locale, null),
        nicknames(recipients));
  }

  /**
   * Sends the notice to every user with write access of the requested clients, through the message system with the
   * forwarding settings of each recipient for personal administrator messages. The details are read again first: when
   * one requested client no longer has a transaction or open position outside the range, the whole request is rejected
   * before any message goes out, so a client who has meanwhile resolved the problem receives nothing. A delivery
   * failure for one client is logged and reported, the other clients are still notified.
   *
   * @param idSecuritycurrency the security
   * @param request            the clients and the optional note
   * @param today              the client's today
   * @param idAdmin            the sending administrator
   * @return the number of users reached and the names of the clients that could not be notified
   * @throws DataViolationException when a requested client is not affected
   */
  public OutsideActiveRangeNoticeResult sendNotices(Integer idSecuritycurrency, OutsideActiveRangeNoticeRequest request,
      LocalDate today, Integer idAdmin) {
    Security security = securityJpaRepository.findById(idSecuritycurrency).orElseThrow(this::notAffected);
    Map<Integer, List<OutsideActiveRangeDetail>> rowsByTenant = getDetails(security, today).stream()
        .collect(Collectors.groupingBy(row -> row.idTenant, LinkedHashMap::new, Collectors.toList()));
    LinkedHashSet<Integer> idTenants = new LinkedHashSet<>(request.idTenants);
    if (idTenants.stream().anyMatch(idTenant -> !rowsByTenant.containsKey(idTenant))) {
      throw notAffected();
    }
    int sentUsers = 0;
    List<String> failedTenantNames = new ArrayList<>();
    for (Integer idTenant : idTenants) {
      List<OutsideActiveRangeDetail> rows = rowsByTenant.get(idTenant);
      try {
        sentUsers += sendToTenant(security, idTenant, rows, request.note, idAdmin);
      } catch (Exception e) {
        log.warn("Notice about security {} outside its active range not delivered to tenant {}", idSecuritycurrency,
            idTenant, e);
        failedTenantNames.add(rows.getFirst().tenantName);
      }
    }
    return new OutsideActiveRangeNoticeResult(sentUsers, failedTenantNames);
  }

  private int sendToTenant(Security security, Integer idTenant, List<OutsideActiveRangeDetail> rows, String note,
      Integer idAdmin) throws Exception {
    int sent = 0;
    for (User user : userJpaRepository.findByIdTenantAndHomeTenantReadOnlyFalse(idTenant)) {
      Locale locale = Locale.forLanguageTag(user.getLocaleStr());
      sendMailInternalExternalService.sendMailInternAndOrExternal(idAdmin, user.getIdUser(),
          composer.subject(security, locale), composer.body(security, rows, locale, note),
          MessageComType.USER_ADMIN_PERSONAL_TO_USER);
      sent++;
    }
    return sent;
  }

  private List<OutsideActiveRangeDetail> getDetails(Security security, LocalDate today) {
    Map<Integer, String> nicknamesByTenant = new HashMap<>();
    return securityJpaRepository.getOutsideActiveRangeDetail(security.getIdSecuritycurrency(), today).stream()
        .map(
            row -> toDetail(security, row,
                nicknamesByTenant.computeIfAbsent(row.getIdTenant(),
                    idTenant -> nicknames(userJpaRepository.findByIdTenantAndHomeTenantReadOnlyFalse(idTenant)))))
        .toList();
  }

  private OutsideActiveRangeDetail toDetail(Security security, IOutsideActiveRangeDetail row, String nicknames) {
    LocalDate date = row.getRowTime().toLocalDate();
    boolean open = "O".equals(row.getRowKind());
    ActiveRangeDeviationKind kind = open ? ActiveRangeDeviationKind.OPEN_AFTER_END
        : security.getActiveFromDate() != null && date.isBefore(security.getActiveFromDate())
            ? ActiveRangeDeviationKind.BEFORE_START
            : ActiveRangeDeviationKind.AFTER_END;
    TransactionType transactionType = row.getTransactionType() == null ? null
        : TransactionType.getTransactionTypeByValue(row.getTransactionType().byteValue());
    return new OutsideActiveRangeDetail(kind, row.getIdTransaction(), row.getIdTenant(), row.getTenantName(), nicknames,
        date, transactionType, row.getUnits() == null ? 0.0 : row.getUnits(), row.getQuotation(),
        row.getPortfolioName(), row.getSecurityaccountName());
  }

  private static String nicknames(List<User> users) {
    return users.stream().map(User::getNickname).filter(Objects::nonNull).collect(Collectors.joining(", "));
  }

  private DataViolationException notAffected() {
    return new DataViolationException("id.tenant", "gt.outside.active.range.not.affected", null);
  }
}
