package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import grafiosch.BaseConstants;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.service.SendMailInternalExternalService;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.defect.SecuritycurrencyDefectService;
import grafioschtrader.dto.CashAccountTransfer;
import grafioschtrader.dto.IMinMaxDateHistoryquote;
import grafioschtrader.dto.MergerApplyRequestDto;
import grafioschtrader.dto.MergerPreviewDto;
import grafioschtrader.dto.SecurityActionTreeData;
import grafioschtrader.dto.SpinOffApplyRequestDto;
import grafioschtrader.dto.SpinOffPreviewDto;
import grafioschtrader.dto.SpinOffWithholdingDto;
import grafioschtrader.dto.SpinOffWithholdingRowDto;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.SecurityTransfer;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.Transaction;
import grafioschtrader.instrument.lookup.SuccessorSecurityProposer;
import grafioschtrader.repository.CashaccountJpaRepository;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecurityTransferJpaRepository;
import grafioschtrader.repository.SecurityaccountJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.IsinChangePairDetector.PerformedPair;
import grafioschtrader.service.SecurityActionSupport.PredecessorTrades;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;

/**
 * Service handling SecurityAction (admin ISIN changes) and SecurityTransfer (user account transfers). Provides methods
 * to create, apply, and reverse ISIN changes, as well as create and reverse security transfers between accounts.
 */
@Service
public class SecurityActionService {

  @Autowired
  private SecurityActionJpaRepository securityActionJpaRepository;

  @Autowired
  private SecurityActionApplicationJpaRepository securityActionApplicationJpaRepository;

  @Autowired
  private SecurityTransferJpaRepository securityTransferJpaRepository;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private TransactionJpaRepository transactionJpaRepository;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private SecuritysplitJpaRepository securitysplitJpaRepository;

  @Autowired
  private SecurityaccountJpaRepository securityaccountJpaRepository;

  @Autowired
  private CashaccountJpaRepository cashaccountJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private UserJpaRepository userJpaRepository;

  @Autowired
  private SendMailInternalExternalService sendMailInternalExternalService;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private EntityManager entityManager;

  @Autowired
  private SecurityActionSupport securityActionSupport;

  @Autowired
  private SpinOffApplyService spinOffApplyService;

  @Autowired
  private MergerApplyService mergerApplyService;

  @Autowired
  private SecurityActionHintService securityActionHintService;

  @Autowired
  private SpinOffParentRefreshService spinOffParentRefreshService;

  @Autowired
  private TenantJpaRepository tenantJpaRepository;

  @Autowired
  private SecuritycurrencyDefectService securitycurrencyDefectService;

  @Autowired
  private GlobalparametersService globalparametersService;

  public SpinOffPreviewDto previewSpinOff(Integer action, Integer tenant) {
    return spinOffApplyService.preview(action, tenant);
  }

  /** The proposed merger bookings of the current tenant. */
  public MergerPreviewDto previewMerger(Integer idSecurityAction) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return mergerApplyService.preview(idSecurityAction, user.getIdTenant());
  }

  /**
   * Applies a merger for the current tenant with one decision per entitled securities account.
   *
   * @param idSecurityAction the merger
   * @param request          the plan version of the confirmed preview and the decisions
   * @return the application with the number of booked and skipped accounts
   */
  public SecurityActionApplication applyMerger(Integer idSecurityAction, MergerApplyRequestDto request) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return mergerApplyService.apply(idSecurityAction, user.getIdTenant(), request);
  }

  /** The child bookings of the current tenant's active application of a spin-off with their withheld tax. */
  public List<SpinOffWithholdingRowDto> getSpinOffWithholding(Integer idSecurityAction) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return spinOffApplyService.withholdingRows(idSecurityAction, user.getIdTenant());
  }

  /**
   * Corrects the withheld tax of child bookings of the current tenant's active application of a spin-off.
   *
   * @param idSecurityAction the spin-off
   * @param withholdings     the corrected amounts per child booking
   */
  public void correctSpinOffWithholding(Integer idSecurityAction, List<SpinOffWithholdingDto> withholdings) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    spinOffApplyService.correctWithholding(idSecurityAction, user, withholdings);
  }

  /**
   * Returns tree data for the SecurityAction TreeTable: the system actions, the current tenant's application status,
   * the actions that concern the tenant, and the tenant's own security transfers. An administrator receives every
   * system action, because administrators maintain them; any other user only those that concern the own tenant, see
   * {@link #affectsTenant}.
   */
  public SecurityActionTreeData getTreeData() {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Integer idTenant = user.getIdTenant();

    List<SecurityAction> systemActions = securityActionJpaRepository.findAllByOrderByActionDateDesc();

    List<SecurityActionApplication> applications = securityActionApplicationJpaRepository.findByIdTenant(idTenant);
    Map<Integer, SecurityActionApplication> appliedMap = applications.stream()
        .collect(Collectors.toMap(a -> a.getSecurityAction().getIdSecurityAction(), a -> a));
    BiPredicate<SecurityAction, Integer> affects = affectsByTrades(idTenant, systemActions);
    Set<Integer> affected = affectedActionIds(systemActions, appliedMap, affects);
    Map<Integer, LocalDate> earlierActionDates = earlierActionDates(systemActions, appliedMap, affects);
    if (!UserAccessHelper.isAdmin(user)) {
      systemActions = systemActions.stream().filter(a -> affected.contains(a.getIdSecurityAction())).toList();
    }

    List<SecurityTransfer> clientTransfers = securityTransferJpaRepository
        .findByIdTenantOrderByTransferDateDesc(idTenant);

    for (SecurityTransfer transfer : clientTransfers) {
      long count = transactionJpaRepository.countTransactionsAfterDate(transfer.getIdSecurityaccountTarget(),
          transfer.getSecurity().getIdSecuritycurrency(), transfer.getTransferDate().atStartOfDay());
      transfer.setReversible(count == 0);
    }

    return new SecurityActionTreeData(systemActions, appliedMap, clientTransfers, affected, earlierActionDates);
  }

  /**
   * Tells whether an action concerns a tenant by its transactions on the old security. The transactions on all old
   * securities are read in one query.
   *
   * @param idTenant      the tenant
   * @param systemActions all system actions
   * @return the test for one of these actions
   */
  private BiPredicate<SecurityAction, Integer> affectsByTrades(Integer idTenant, List<SecurityAction> systemActions) {
    Set<Integer> oldSecurityIds = systemActions.stream().map(a -> a.getSecurityOld().getIdSecuritycurrency())
        .collect(Collectors.toSet());
    Map<Integer, List<Transaction>> tradesBySecurity = oldSecurityIds.isEmpty() ? Map.of()
        : transactionJpaRepository.findByIdTenantAndSecurity_idSecuritycurrencyIn(idTenant, oldSecurityIds).stream()
            .collect(Collectors.groupingBy(t -> t.getSecurity().getIdSecuritycurrency()));
    Map<Integer, List<Securitysplit>> splitsBySecurity = new HashMap<>();
    return (action, idSecurity) -> tradesBySecurity.containsKey(idSecurity)
        && affectsTenant(action, tradesBySecurity.get(idSecurity), splitsBySecurity.computeIfAbsent(idSecurity,
            securitysplitJpaRepository::findByIdSecuritycurrencyOrderBySplitDateAsc));
  }

  /**
   * IDs of the system actions that concern a tenant. An action the tenant has applied always concerns it. A later step
   * of a chain also concerns a tenant that still holds only a predecessor of its old security, because it has not
   * applied the earlier step.
   *
   * @param systemActions all system actions
   * @param applications  the applications of the tenant by action, including reversed ones
   * @param affects       whether an action concerns the tenant by its transactions on a security
   * @return the IDs of the actions that concern the tenant
   */
  private static Set<Integer> affectedActionIds(List<SecurityAction> systemActions,
      Map<Integer, SecurityActionApplication> applications, BiPredicate<SecurityAction, Integer> affects) {
    Set<Integer> affected = new HashSet<>();
    for (SecurityAction action : systemActions) {
      Integer idSecurityOld = action.getSecurityOld().getIdSecuritycurrency();
      if (applications.containsKey(action.getIdSecurityAction()) || affects.test(action, idSecurityOld)
          || SecurityActionChain.earlierActions(systemActions, idSecurityOld, action.getActionDate()).stream()
              .filter(earlier -> !isApplied(applications.get(earlier.getIdSecurityAction())))
              // The parent of a spin-off may be sold afterwards, its target remains
              .anyMatch(
                  earlier -> affects.test(earlier.getActionType() == SecurityActionType.SPIN_OFF ? earlier : action,
                      earlier.getSecurityOld().getIdSecuritycurrency()))) {
        affected.add(action.getIdSecurityAction());
      }
    }
    return affected;
  }

  /**
   * Dates of the actions a tenant has to apply first, by the action that waits for them. Applying a waiting action is
   * refused with the same rule, see {@link SecurityActionSupport#requireEarlierActionsApplied}.
   */
  private static Map<Integer, LocalDate> earlierActionDates(List<SecurityAction> systemActions,
      Map<Integer, SecurityActionApplication> applications, BiPredicate<SecurityAction, Integer> affects) {
    Map<Integer, LocalDate> dates = new HashMap<>();
    for (SecurityAction action : systemActions) {
      if (!isApplied(applications.get(action.getIdSecurityAction()))) {
        SecurityActionChain
            .firstToApply(
                SecurityActionChain.earlierActions(systemActions, action.getSecurityOld().getIdSecuritycurrency(),
                    action.getActionDate()),
                earlier -> isApplied(applications.get(earlier.getIdSecurityAction())),
                earlier -> affects.test(earlier, earlier.getSecurityOld().getIdSecuritycurrency()))
            .ifPresent(first -> dates.put(action.getIdSecurityAction(), first.getActionDate()));
      }
    }
    return dates;
  }

  private static boolean isApplied(SecurityActionApplication application) {
    return application != null && !application.isReversed();
  }

  /**
   * Whether an action concerns a tenant that has not applied it. Both kinds concern a tenant that held the old security
   * when the action took effect, that is at the end of the day before the action date, the entitlement of a spin-off.
   * An ISIN change also concerns a tenant that bought on the action date itself, or that has transactions after it,
   * because applying moves them to the new security. A tenant that sold everything before the action date is not
   * concerned.
   *
   * @param action the system action
   * @param trades the tenant's transactions on the old security
   * @param splits the splits of the old security, ascending by date
   * @return true when the tenant has to apply the action
   */
  static boolean affectsTenant(SecurityAction action, List<Transaction> trades, List<Securitysplit> splits) {
    LocalDate actionDate = action.getActionDate();
    if (!SpinOffApplyService.entitlement(trades, splits, actionDate).isEmpty()) {
      return true;
    }
    return action.getActionType() == SecurityActionType.ISIN_CHANGE
        && (trades.stream().anyMatch(t -> t.getTransactionDate().isAfter(actionDate))
            || !remainingUnitsByAccount(trades, splits, actionDate, Set.of()).isEmpty());
  }

  /**
   * Resolves the old security of an ISIN change before its successor is looked up and it is recorded: the instrument
   * the request names by its id, otherwise the only public one with the old ISIN.
   *
   * @param action the ISIN change as the administrator entered it
   * @return the old security
   * @throws DataViolationException when the named instrument is private or has another ISIN, when no public instrument
   *                                has the old ISIN, when several have it and none was chosen, or when a spin-off of it
   *                                is recorded after the ISIN change
   */
  public Security resolveOldSecurity(SecurityAction action) {
    Security old = findOldSecurity(action);
    // Refused here already, because the lookup of the successor may take tens of seconds
    securityActionSupport.requireNoLaterSpinOff(old, action.getActionDate());
    return old;
  }

  private Security findOldSecurity(SecurityAction action) {
    Integer idSecurityOld = action.getSecurityOld() == null ? null : action.getSecurityOld().getIdSecuritycurrency();
    if (idSecurityOld != null) {
      Security old = securityJpaRepository.findById(idSecurityOld)
          .orElseThrow(() -> new DataViolationException("isin.old", "gt.security.action.old.isin.not.found", null));
      SecurityActionSupport.requireNamedOldSecurity(old, action.getIsinOld());
      return old;
    }
    List<Security> candidates = securityJpaRepository.findByIsin(action.getIsinOld()).stream()
        .filter(old -> old.getIdTenantPrivate() == null).toList();
    if (candidates.isEmpty()) {
      throw new DataViolationException("isin.old", "gt.security.action.old.isin.not.found", null);
    }
    if (candidates.size() > 1) {
      throw new DataViolationException("isin.old", "gt.security.action.old.ambiguous",
          new Object[] { action.getIsinOld() });
    }
    return candidates.getFirst();
  }

  /**
   * Admin creates an ISIN change event. The old security is locked first, so that two concurrent recordings cannot both
   * pass the check against a second successor. If the new ISIN already exists in the currency of the old security,
   * references the existing security; otherwise it creates the successor through the normal save path of a security, so
   * that its connectors are checked and its prices, dividends and splits are loaded by the usual tasks. The successor
   * is the proposal of {@link SuccessorSecurityProposer}, built from the security lookup for the new ISIN, or, without
   * one, a copy of the old security. Counts affected tenants, those holding only a predecessor of the old security
   * included, and sends internal mail notifications. An old security that no tenant holds on the action date is ended
   * on that date, see {@link #endOldSecurityWithoutHoldings}. When a tenant holds it on that date but no price for the
   * pair can be found, the returned action is marked with {@link SecurityAction#isPairPriceMissing()}, because applying
   * it would fail until a quote is added.
   *
   * @param action        the ISIN change as the administrator entered it
   * @param idSecurityOld the old security, see {@link #resolveOldSecurity}
   * @param proposal      the successor proposed from the lookup; empty when the old security is to be copied. It is
   *                      ignored when a security with the new ISIN already exists.
   * @return the saved ISIN change
   * @throws Exception when the successor cannot be saved, e.g. because a connector check fails
   */
  @Transactional(rollbackFor = Exception.class)
  public SecurityAction createSecurityAction(SecurityAction action, Integer idSecurityOld, Optional<Security> proposal)
      throws Exception {
    // The first statement of the transaction, so that everything read afterwards is as recent as the lock
    Security securityOld = securityJpaRepository.findByIdForSecurityAction(idSecurityOld)
        .orElseThrow(() -> new DataViolationException("isin.old", "gt.security.action.old.isin.not.found", null));
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (action.getActionType() == SecurityActionType.SPIN_OFF || action.getActionType() == SecurityActionType.MERGER) {
      throw new DataViolationException("action.type", "gt.security.action.immutable", null);
    }
    action.setAllotments(List.of());
    SecurityActionSupport.requireNamedOldSecurity(securityOld, action.getIsinOld());
    action.setIsinOld(securityOld.getIsin());
    validateIsinChange(action, securityOld);
    securityActionSupport.requireNoSuccessor(securityOld);
    securityActionSupport.requireNoLaterSpinOff(securityOld, action.getActionDate());

    action.setSecurityNew(findOrCreateSuccessor(action, securityOld, proposal));
    action.setSecurityOld(securityOld);
    action.setCreatedBy(user.getIdUser());
    action.setCreationTime(LocalDateTime.now());

    LocalDate actionDate = action.getActionDate();
    List<Transaction> transactions = transactionJpaRepository.findBySecurity_idSecuritycurrency(idSecurityOld);
    List<PredecessorTrades> predecessors = securityActionSupport.predecessorTrades(idSecurityOld, actionDate,
        actionDate);
    Set<Integer> affectedTenantIds = Stream
        .concat(transactions.stream(), predecessors.stream().flatMap(p -> p.trades().stream()))
        .map(Transaction::getIdTenant).collect(Collectors.toCollection(TreeSet::new));
    action.setAffectedCount(affectedTenantIds.size());
    boolean heldOnActionDate = predecessors.stream().anyMatch(PredecessorTrades::isHeld)
        || !remainingUnitsByAccount(transactions,
            securitysplitJpaRepository.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecurityOld), actionDate, Set.of())
                .isEmpty();
    if (!heldOnActionDate) {
      endOldSecurityWithoutHoldings(securityOld, actionDate);
    }

    SecurityAction savedAction = securityActionJpaRepository.save(action);
    savedAction.setPairPriceMissing(heldOnActionDate && findPairPrice(savedAction).isEmpty());
    notifyOfIsinChange(savedAction, user.getIdUser(), affectedTenantIds);
    securityActionHintService.refresh(List.of(idSecurityOld));
    return savedAction;
  }

  /** Checks what the administrator entered for an ISIN change, before anything is read or created for it. */
  private static void validateIsinChange(SecurityAction action, Security securityOld) {
    if (!StringUtils.hasText(action.getIsinNew()) || action.getIsinNew().equals(securityOld.getIsin())) {
      throw new DataViolationException("isin.new", "gt.security.action.new.isin.required", null);
    }
    // Validate split ratio: both must be set and > 0, or both null
    if ((action.getFromFactor() != null) != (action.getToFactor() != null)
        || (action.getFromFactor() != null && (action.getFromFactor() <= 0 || action.getToFactor() <= 0))) {
      throw new DataViolationException("from.factor", "gt.security.action.split.ratio.invalid", null);
    }
    if (action.getFractionPrice() != null && !(action.getFractionPrice() > 0)) {
      throw new DataViolationException("fraction.price", "gt.security.action.fraction.price.invalid", null);
    }
  }

  /**
   * The successor of an ISIN change: the instrument with the new ISIN in the currency of the old security, created when
   * it does not exist. The pair is converted by units only, so a successor requested in another currency is refused; a
   * private instrument cannot succeed a public one.
   */
  private Security findOrCreateSuccessor(SecurityAction action, Security securityOld, Optional<Security> proposal)
      throws Exception {
    Security requested = action.getSecurityNew();
    if (requested != null && requested.getIdSecuritycurrency() != null) {
      requested = securityJpaRepository.findById(requested.getIdSecuritycurrency())
          .filter(s -> action.getIsinNew().equals(s.getIsin())).orElseThrow(
              () -> new DataViolationException("isin.new", "gt.security.action.merger.successor.not.found", null));
    }
    if (requested != null && requested.getCurrency() != null
        && !requested.getCurrency().equals(securityOld.getCurrency())) {
      throw new DataViolationException("isin.new", "gt.security.action.successor.currency",
          new Object[] { requested.getCurrency(), securityOld.getCurrency() });
    }
    Security existing = securityJpaRepository.findByIsinAndCurrency(action.getIsinNew(), securityOld.getCurrency());
    if (existing != null) {
      if (existing.getIdTenantPrivate() != null) {
        throw new DataViolationException("isin.new", "gt.security.action.successor.private",
            new Object[] { action.getIsinNew(), securityOld.getCurrency() });
      }
      return existing;
    }
    return securityJpaRepository.saveOnlyAttributes(
        proposal.orElseGet(() -> copySecurityWithNewIsin(securityOld, action.getIsinNew(), action.getActionDate())),
        null, Set.of());
  }

  /** Sends an internal mail about a recorded ISIN change to the user of every affected tenant. */
  private void notifyOfIsinChange(SecurityAction action, Integer idUserFrom, Set<Integer> affectedTenantIds) {
    for (Integer idTenant : affectedTenantIds) {
      try {
        userJpaRepository.findByIdTenant(idTenant)
            .ifPresent(tenantUser -> sendMailInternalExternalService.sendInternalMail(idUserFrom,
                tenantUser.getIdUser(), "ISIN Change: " + action.getIsinOld() + " -> " + action.getIsinNew(),
                "Security ISIN " + action.getIsinOld() + " changed to " + action.getIsinNew() + " on "
                    + action.getActionDate() + ". Apply in Security Actions."));
      } catch (Exception e) {
        // Don't fail the whole operation if one mail fails
      }
    }
  }

  /**
   * Deletes a security action that is applied at no tenant. The records of applications that were reversed go with it;
   * they carry no bookings anymore. The action is locked first, so that no tenant applies it meanwhile. Deleting a
   * spin-off enqueues the parent refresh, which restores the provider split of its action date together with the
   * provider's series.
   *
   * @param idSecurityAction the action to delete
   * @throws DataViolationException when the action does not exist or a client or simulation environment has it applied
   */
  @Transactional
  public void deleteSecurityAction(Integer idSecurityAction) {
    SecurityAction action = securityActionJpaRepository.findByIdForUpdate(idSecurityAction)
        .orElseThrow(() -> new DataViolationException("id.security.action", "gt.security.action.not.found", null));
    List<SecurityActionApplication> applications = securityActionApplicationJpaRepository
        .findBySecurityAction_IdSecurityAction(idSecurityAction);
    List<SecurityActionApplication> active = applications.stream().filter(SecurityActionService::isApplied).toList();
    if (!active.isEmpty()) {
      throw securityActionSupport.protectedByApplications(active,
          new DataViolationException("id.security.action", "gt.security.action.has.applications", null));
    }
    securityActionApplicationJpaRepository.deleteAll(applications);
    securityActionApplicationJpaRepository.flush();
    securityActionJpaRepository.delete(action);
    Integer idSecurityOld = action.getSecurityOld().getIdSecuritycurrency();
    if (action.getActionType() == SecurityActionType.SPIN_OFF) {
      spinOffParentRefreshService.enqueue(idSecurityOld);
    }
    securityActionHintService.refresh(List.of(idSecurityOld));
  }

  /**
   * Applies an ISIN change for the current tenant. First bulk-reassigns all post-action-date transactions to the new
   * security, then creates SELL/BUY pairs for the position remaining up to and including the action date. Finally
   * schedules a holdings rebuild task.
   * <p>
   * The pair is priced with {@link #findPairPrice}, so it is booked in the share basis the units were traded in even
   * when the old security has been re-based by a later split. Without a closing price on the action date it falls back
   * to the exchange value of the fraction price and then to the last closing price of a history that ended before the
   * action date; the returned application names the source. Splits of the successor that only repeat the corporate
   * event of this ISIN change are removed by {@link #removeRedundantSuccessorSplits}.
   * </p>
   * <p>
   * An ISIN change with a fraction price, typically the merger of two funds, books a third transaction per securities
   * account: the sale of the fractional part of the converted units at that price, see {@link #sellFraction}.
   * </p>
   * <p>
   * A securities account in which the tenant has already carried out the ISIN change receives no second pair; see
   * {@link IsinChangePairDetector}. A pair the system created in an application whose records were lost is taken over
   * by this application and priced again, see {@link #adoptSystemPair}. A pair the user entered keeps its amounts and
   * is only linked to the application, see {@link #linkUserPair}, so that the German tax help continues its lots
   * instead of realizing a gain; reversing the application removes the link and leaves the pair in place. The returned
   * application carries the number of such accounts.
   * </p>
   * <p>
   * <b>Why direct save() instead of saveOnlyAttributes():</b> The SELL/BUY pair is saved via
   * {@code transactionJpaRepository.save()} intentionally, bypassing the business rule checks in
   * {@code TransactionJpaRepositoryImpl}. After the bulk reassignment of post-action-date transactions (including
   * dividends, finance costs, etc.) to the new security, the standard plausibility checks would fail — e.g. dividend
   * transactions would reference a security the tenant no longer holds, and units integrity checks would be
   * inconsistent. Since the holdings are fully rebuilt via a scheduled task after this operation, the intermediate
   * state is acceptable. The closedUntil restriction is also intentionally bypassed because ISIN changes are
   * system-level operations that must succeed regardless of user-defined closed periods.
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public SecurityActionApplication applySecurityAction(Integer idSecurityAction) {
    return applySecurityAction(idSecurityAction, null);
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  public SecurityActionApplication applySecurityAction(Integer idSecurityAction, SpinOffApplyRequestDto request) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Integer idTenant = user.getIdTenant();

    SecurityAction action = securityActionJpaRepository.findById(idSecurityAction)
        .orElseThrow(() -> new DataViolationException("id.security.action", "gt.security.action.not.found", null));
    if (action.getActionType() == SecurityActionType.SPIN_OFF) {
      return spinOffApplyService.apply(idSecurityAction, idTenant, request);
    }
    if (action.getActionType() == SecurityActionType.MERGER) {
      // A merger is applied with its own decisions per account through applyMerger
      throw new DataViolationException("action.type", "gt.security.action.immutable", null);
    }
    tenantJpaRepository.lockMonitoringTenant(idTenant);

    Optional<SecurityActionApplication> existing = securityActionApplicationJpaRepository
        .findBySecurityAction_IdSecurityActionAndIdTenant(idSecurityAction, idTenant);
    if (existing.isPresent() && !existing.get().isReversed()) {
      throw new DataViolationException("id.security.action", "gt.security.action.already.applied", null);
    }

    securityActionSupport.requireEarlierActionsApplied(action, idTenant);

    // Check tenant has any transactions for old security before proceeding
    List<Transaction> allTenantTransactions = transactionJpaRepository.findByIdTenantAndIdSecurity(idTenant,
        action.getSecurityOld().getIdSecuritycurrency());
    if (allTenantTransactions.isEmpty()) {
      throw new DataViolationException("id.security.action", "gt.security.action.no.holdings", null);
    }
    if (allTenantTransactions.stream()
        .anyMatch(t -> t.getSecurityActionRole() != null && t.getTransactionDate().isAfter(action.getActionDate()))) {
      throw new DataViolationException("action.date", "gt.security.action.isin.change.spinoff.conflict", null);
    }
    if (allTenantTransactions.stream()
        .anyMatch(t -> t.isSimulationOpening() && t.getTransactionDate().isAfter(action.getActionDate()))) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.simulation.opening.protected", null);
    }

    List<Securitysplit> oldSplits = securitysplitJpaRepository
        .findByIdSecuritycurrencyOrderBySplitDateAsc(action.getSecurityOld().getIdSecuritycurrency());
    List<PerformedPair> performedPairs = IsinChangePairDetector.detect(action, oldSplits, allTenantTransactions,
        transactionJpaRepository.findByIdTenantAndIdSecurity(idTenant,
            action.getSecurityNew().getIdSecuritycurrency()));
    Set<Integer> performedAccounts = performedPairs.stream().map(pair -> pair.sell().getIdSecurityaccount())
        .collect(Collectors.toSet());
    Map<Integer, Double> unitsByAccount = remainingUnitsByAccount(allTenantTransactions, oldSplits,
        action.getActionDate(), performedAccounts);

    // Sale and purchase per securities account, and the sale of a fraction settled in cash
    int rowsPerAccount = action.getFractionPrice() == null ? 2 : 3;
    int rows = rowsPerAccount
        * (int) unitsByAccount.keySet().stream().filter(idSecurityaccount -> securityaccountJpaRepository
            .findByIdSecuritycashAccountAndIdTenant(idSecurityaccount, idTenant) != null).count();
    transactionJpaRepository.throwWhenTransactionLimitReached(idTenant, rows);

    // Price of one old unit on the action date, in the share basis that was traded on that day; a new pair needs it
    Optional<IsinChangePairPrice> pairPrice = findPairPrice(action);
    if (!unitsByAccount.isEmpty() && pairPrice.isEmpty()) {
      throw new DataViolationException("action.date", "gt.security.action.no.pair.price", null);
    }

    // The successor may have inherited the corporate event of this ISIN change as a split of its own
    SecurityActionTerms terms = SecurityActionTerms.of(action, oldSplits);
    removeRedundantSuccessorSplits(action, terms);

    // Save the application record first to get its ID for tagging transactions
    SecurityActionApplication application = securityActionApplicationJpaRepository
        .save(prepareApplication(existing, action, idTenant));
    Integer appId = application.getIdSecurityActionApp();

    // Step 1: Bulk reassign all transactions after the action date to the new security. The action date itself stays
    // with the old security, because the SELL/BUY pair below is priced with its close of that very day. A sale that
    // already carried out the ISIN change stays with the old security, even when it is dated after the action date.
    List<Integer> excludedIds = performedPairs.stream().map(pair -> pair.sell().getIdTransaction()).toList();
    transactionJpaRepository.recordReassignedTransactions(idTenant, action.getSecurityOld().getIdSecuritycurrency(),
        appId, action.getActionDate(), excludedIds.isEmpty() ? List.of(-1) : excludedIds);
    transactionJpaRepository.reassignTransactionsToNewSecurity(action.getSecurityNew().getIdSecuritycurrency(), appId);
    entityManager.flush();
    entityManager.clear();

    // Steps 2-5: Take over the pairs the system created before, then create the pairs that are still missing
    Transaction[] firstPair = bookPairs(action, terms, idTenant, performedPairs, unitsByAccount, pairPrice, appId);
    application.setIdTransactionSell(firstPair == null ? null : firstPair[0].getIdTransaction());
    application.setIdTransactionBuy(firstPair == null ? null : firstPair[1].getIdTransaction());
    application = securityActionApplicationJpaRepository.save(application);
    application.setAlreadyPerformedCount(performedPairs.size());
    if (firstPair != null && pairPrice.isPresent()) {
      IsinChangePairPrice price = pairPrice.get();
      application.setPairPrice(price.price(), price.source(), price.quoteDate());
    }

    if (securityActionSupport.isMainClient(idTenant)) {
      action.setAppliedCount(action.getAppliedCount() + 1);
      securityActionJpaRepository.save(action);
    }

    // Step 6: Schedule holdings rebuild for this tenant
    taskDataChangeJpaRepository.save(new TaskDataChange(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now().plusMinutes(1), idTenant, Tenant.class.getSimpleName()));

    return application;
  }

  private SecurityActionApplication prepareApplication(Optional<SecurityActionApplication> existing,
      SecurityAction action, Integer idTenant) {
    SecurityActionApplication application = existing.orElse(new SecurityActionApplication());
    application.setSecurityAction(action);
    application.setIdTenant(idTenant);
    application.setAppliedTime(LocalDateTime.now());
    application.setReversed(false);
    return application;
  }

  /**
   * Takes over the pairs an earlier application created and books the pairs that are still missing.
   *
   * @return sale and purchase of the first pair taken over or created, null when there is none
   */
  private Transaction[] bookPairs(SecurityAction action, SecurityActionTerms terms, Integer idTenant,
      List<PerformedPair> performedPairs, Map<Integer, Double> unitsByAccount, Optional<IsinChangePairPrice> pairPrice,
      Integer appId) {
    double closePrice = pairPrice.map(IsinChangePairPrice::price).orElse(0.0);
    Transaction[] firstPair = null;
    for (PerformedPair pair : performedPairs) {
      if (pair.systemCreated()) {
        Transaction[] adopted = adoptSystemPair(pair, action, pairPrice, appId);
        firstPair = firstPair == null ? adopted : firstPair;
      } else {
        linkUserPair(pair, appId);
      }
    }
    for (Map.Entry<Integer, Double> entry : unitsByAccount.entrySet()) {
      Transaction[] created = createPair(action, terms, idTenant, entry.getKey(), entry.getValue(), closePrice, appId);
      firstPair = firstPair == null ? created : firstPair;
    }
    return firstPair;
  }

  /**
   * Units of the old security per securities account at the end of the action date, in the share basis of that day,
   * keeping only the accounts that still hold a position and in which the ISIN change has not been carried out already.
   *
   * @param transactions      transactions on the old security
   * @param splits            the splits of the old security; a split dated on the action date converts earlier trades
   * @param actionDate        the action date
   * @param performedAccounts the securities accounts to leave out
   */
  static Map<Integer, Double> remainingUnitsByAccount(List<Transaction> transactions, List<Securitysplit> splits,
      LocalDate actionDate, Set<Integer> performedAccounts) {
    Map<Integer, Double> unitsByAccount = transactions.stream().filter(t -> !t.getTransactionDate().isAfter(actionDate))
        .filter(t -> t.getIdSecurityaccount() != null && !performedAccounts.contains(t.getIdSecurityaccount()))
        .collect(Collectors.groupingBy(Transaction::getIdSecurityaccount, Collectors.summingDouble(t -> {
          if (t.getTransactionType() == TransactionType.ACCUMULATE) {
            return SpinOffApplyService.unitsOnDate(t, splits, actionDate);
          } else if (t.getTransactionType() == TransactionType.REDUCE) {
            return -SpinOffApplyService.unitsOnDate(t, splits, actionDate);
          }
          return 0.0;
        })));
    unitsByAccount.replaceAll((_, units) -> DataBusinessHelper.round(units));
    unitsByAccount.values().removeIf(units -> units <= 0);
    return unitsByAccount;
  }

  /**
   * Creates the SELL/BUY pair of one securities account. It uses direct save(), see the Javadoc of
   * {@link #applySecurityAction} for the rationale.
   *
   * @return sale and purchase, or null when the securities account does not belong to the tenant
   */
  private Transaction[] createPair(SecurityAction action, SecurityActionTerms terms, Integer idTenant,
      Integer idSecurityaccount, double units, double closePrice, Integer appId) {
    Securityaccount securityaccount = securityaccountJpaRepository
        .findByIdSecuritycashAccountAndIdTenant(idSecurityaccount, idTenant);
    if (securityaccount == null) {
      return null;
    }
    double buyUnits = terms.convertUnits(units);
    double buyPrice = terms.convertPrice(closePrice);
    Transaction sellTx = transactionJpaRepository
        .save(createSecurityTransaction(idTenant, idSecurityaccount, securityaccount, action.getSecurityOld(), units,
            closePrice, TransactionType.REDUCE, action.getActionDate(), appId));
    Transaction buyTx = createSecurityTransaction(idTenant, idSecurityaccount, securityaccount, action.getSecurityNew(),
        buyUnits, buyPrice, TransactionType.ACCUMULATE, action.getActionDate(), appId);
    buyTx.setConnectedIdTransaction(sellTx.getIdTransaction());
    buyTx = transactionJpaRepository.save(buyTx);
    sellTx.setConnectedIdTransaction(buyTx.getIdTransaction());
    transactionJpaRepository.save(sellTx);
    sellFraction(action, idTenant, idSecurityaccount, securityaccount, buyUnits, appId);
    return new Transaction[] { sellTx, buyTx };
  }

  /**
   * Settles the fractional part of the converted units in cash when the ISIN change carries a fraction price: a sale of
   * that part of the successor at the fraction price on the action date. The purchase of the pair still takes over all
   * converted units at the value of the old position, so the sale realizes the gain or loss of the fraction and credits
   * the cash settlement to the cash account, as the bank's statement shows it. It is tagged with the application, so
   * that reversing the ISIN change deletes it with the pair.
   *
   * @param buyUnits the converted units of the successor, fraction included
   */
  private void sellFraction(SecurityAction action, Integer idTenant, Integer idSecurityaccount,
      Securityaccount securityaccount, double buyUnits, Integer appId) {
    double fraction = fractionToSettle(buyUnits, action.getFractionPrice());
    if (fraction > 0) {
      transactionJpaRepository
          .save(createSecurityTransaction(idTenant, idSecurityaccount, securityaccount, action.getSecurityNew(),
              fraction, action.getFractionPrice(), TransactionType.REDUCE, action.getActionDate(), appId));
    }
  }

  /**
   * The part of the converted units that the fund or issuer pays out in cash instead of delivering it. Units that are
   * whole within the rounding of the converted units have no fraction.
   *
   * @param units         the converted units of the successor
   * @param fractionPrice the price of the cash settlement, null when fractions are delivered
   * @return the fraction to sell, 0 when there is none or fractions are delivered
   */
  static double fractionToSettle(double units, Double fractionPrice) {
    if (fractionPrice == null) {
      return 0;
    }
    double fraction = DataBusinessHelper.round(units - Math.floor(DataBusinessHelper.round(units)));
    return fraction > 0 && fraction < 1 ? fraction : 0;
  }

  /**
   * Takes over a pair an earlier application of this ISIN change created and whose records were lost. The pair is
   * tagged with the application, so that reversing it deletes the pair, and it is priced again like a new pair: the
   * sale on the action date with the price of the pair, a sale on another day with the closing price of its day, both
   * in the share basis traded on that day, the purchase with the same amount. Older applications priced it with the
   * split-adjusted close.
   *
   * @param pairPrice the price of a pair on the action date, see {@link #findPairPrice}
   * @return sale and purchase as saved
   */
  private Transaction[] adoptSystemPair(PerformedPair pair, SecurityAction action,
      Optional<IsinChangePairPrice> pairPrice, Integer appId) {
    Transaction sellTx = transactionJpaRepository.findById(pair.sell().getIdTransaction()).orElseThrow();
    Transaction buyTx = transactionJpaRepository.findById(pair.buy().getIdTransaction()).orElseThrow();
    double sellPrice = sellTx.getTransactionDate().equals(action.getActionDate()) ? pairPrice
        .orElseThrow(() -> new DataViolationException("action.date", "gt.security.action.no.pair.price", null)).price()
        : getAsTradedClose(action.getSecurityOld().getIdSecuritycurrency(), sellTx.getTransactionDate(), "action.date",
            "gt.security.action.no.price.on.date");
    double amount = sellTx.getUnits() * sellPrice;
    sellTx.setQuotation(sellPrice);
    sellTx.setCashaccountAmount(amount);
    sellTx.setIdSecurityActionApp(appId);
    buyTx.setQuotation(amount / buyTx.getUnits());
    buyTx.setCashaccountAmount(-amount);
    buyTx.setIdSecurityActionApp(appId);
    return new Transaction[] { transactionJpaRepository.save(sellTx), transactionJpaRepository.save(buyTx) };
  }

  /**
   * Links a pair the user entered to the application, the way a pair of the system is linked: both carry the
   * application and point to each other. Amounts, prices and the note stay as entered. A pair of which one side is
   * already linked to another transaction, such as a margin position, stays untouched.
   */
  private void linkUserPair(PerformedPair pair, Integer appId) {
    Transaction sellTx = transactionJpaRepository.findById(pair.sell().getIdTransaction()).orElseThrow();
    Transaction buyTx = transactionJpaRepository.findById(pair.buy().getIdTransaction()).orElseThrow();
    if (sellTx.getConnectedIdTransaction() == null && buyTx.getConnectedIdTransaction() == null) {
      sellTx.setIdSecurityActionApp(appId);
      sellTx.setConnectedIdTransaction(buyTx.getIdTransaction());
      buyTx.setIdSecurityActionApp(appId);
      buyTx.setConnectedIdTransaction(sellTx.getIdTransaction());
      transactionJpaRepository.saveAll(List.of(sellTx, buyTx));
    }
  }

  /**
   * Removes the link of the pairs the user entered from the application, so that they stay in place with their former
   * state. They are the sales of the old security linked to a purchase; transactions reassigned to the successor are no
   * sales of the old security.
   */
  private void unlinkUserPairs(List<Transaction> appTransactions, Integer idOldSecurity) {
    transactionJpaRepository.saveAll(releaseUserPairs(appTransactions, idOldSecurity));
  }

  /**
   * Clears application and link of the user's pairs among the transactions of an application.
   *
   * @param appTransactions the transactions carrying the application
   * @param idOldSecurity   the old security of the ISIN change
   * @return the released transactions, sale and purchase of every user pair
   */
  static List<Transaction> releaseUserPairs(List<Transaction> appTransactions, Integer idOldSecurity) {
    Map<Integer, Transaction> byId = appTransactions.stream()
        .collect(Collectors.toMap(Transaction::getIdTransaction, t -> t));
    List<Transaction> unlinked = new ArrayList<>();
    for (Transaction sellTx : appTransactions) {
      Transaction buyTx = sellTx.getConnectedIdTransaction() == null ? null
          : byId.get(sellTx.getConnectedIdTransaction());
      if (sellTx.getTransactionType() == TransactionType.REDUCE && buyTx != null
          && !IsinChangePairDetector.SYSTEM_CREATED.equals(sellTx.getNote())
          && idOldSecurity.equals(sellTx.getSecurity().getIdSecuritycurrency())) {
        for (Transaction t : List.of(sellTx, buyTx)) {
          t.setIdSecurityActionApp(null);
          t.setConnectedIdTransaction(null);
          unlinked.add(t);
        }
      }
    }
    return unlinked;
  }

  /**
   * Reverses an applied ISIN change for the current tenant; a spin-off and a merger are reversed by their own services.
   * Moves exactly the transactions back that applying had moved, deletes the system-created SELL/BUY pair, marks the
   * application as reversed, and schedules a holdings rebuild task. A chain is reversed from its last step backwards.
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void reverseSecurityAction(Integer idSecurityAction) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Integer idTenant = user.getIdTenant();
    tenantJpaRepository.lockMonitoringTenant(idTenant);

    SecurityActionApplication application = securityActionApplicationJpaRepository
        .findBySecurityAction_IdSecurityActionAndIdTenant(idSecurityAction, idTenant)
        .orElseThrow(() -> new DataViolationException("id.security.action", "gt.security.action.not.applied", null));

    if (application.isReversed()) {
      throw new DataViolationException("id.security.action", "gt.security.action.already.reversed", null);
    }

    SecurityAction action = application.getSecurityAction();
    if (action.getActionType() == SecurityActionType.SPIN_OFF) {
      spinOffApplyService.reverse(idSecurityAction, idTenant);
      return;
    }
    if (action.getActionType() == SecurityActionType.MERGER) {
      mergerApplyService.reverse(idSecurityAction, idTenant);
      return;
    }
    Integer appId = application.getIdSecurityActionApp();
    List<Transaction> appTransactions = transactionJpaRepository.findByIdSecurityActionApp(appId);
    securityActionSupport.requireNoDependentAction(action, application, idTenant,
        "gt.security.action.isin.change.reverse.blocked.action");
    assertNoSpinOffEntitlement(appTransactions);

    // Step 1: Release the pairs the user entered, then revert bulk-reassigned transactions back to old security
    unlinkUserPairs(appTransactions, action.getSecurityOld().getIdSecuritycurrency());
    transactionJpaRepository.flush();
    transactionJpaRepository.revertReassignedTransactions(action.getSecurityOld().getIdSecuritycurrency(), appId);
    transactionJpaRepository.deleteReassignedTransactionRecords(appId);

    // Step 2: Delete system-created SELL/BUY transactions
    List<Transaction> systemTransactions = transactionJpaRepository.findByIdSecurityActionApp(appId).stream()
        .filter(t -> "System-Created".equals(t.getNote())).collect(Collectors.toList());
    // Clear connected references before deleting
    for (Transaction t : systemTransactions) {
      t.setConnectedIdTransaction(null);
    }
    transactionJpaRepository.saveAll(systemTransactions);
    transactionJpaRepository.flush();
    transactionJpaRepository.deleteAll(systemTransactions);

    application.setReversed(true);
    application.setIdTransactionSell(null);
    application.setIdTransactionBuy(null);
    securityActionApplicationJpaRepository.save(application);

    if (securityActionSupport.isMainClient(idTenant)) {
      action.setAppliedCount(Math.max(0, action.getAppliedCount() - 1));
      securityActionJpaRepository.save(action);
    }

    // Schedule holdings rebuild for this tenant
    taskDataChangeJpaRepository.save(new TaskDataChange(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now().plusMinutes(1), idTenant, Tenant.class.getSimpleName()));
  }

  /**
   * Creates a security transfer between two securities accounts. Routes through TransactionJpaRepositoryImpl
   * (saveOnlyAttributes / updateCreateCashaccountTransfer) so that closedUntil, trading period, overdraft, units
   * integrity, and holdings adjustments are all enforced. Creates 4 transactions: SELL in source, WITHDRAWAL from
   * source cashaccount, DEPOSIT to target cashaccount, BUY in target.
   */
  @Transactional
  public SecurityTransfer createTransfer(SecurityTransfer transfer) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Integer idTenant = user.getIdTenant();
    transactionJpaRepository.throwWhenTransactionLimitReached(idTenant, 4);
    transfer.setIdTenant(idTenant);

    TransferContext ctx = validateAndPrepareTransfer(transfer, idTenant);

    transfer.setQuotation(ctx.closePrice);
    transfer.setCreationTime(LocalDateTime.now());
    transfer = securityTransferJpaRepository.save(transfer);

    Transaction sellTx = createAndSaveSellTransaction(ctx, transfer.getIdSecurityTransfer());
    createAndSaveCashTransfer(ctx, transfer.getIdSecurityTransfer());
    Transaction buyTx = createAndSaveBuyTransaction(ctx, transfer.getIdSecurityTransfer());

    transfer.setIdTransactionSell(sellTx.getIdTransaction());
    transfer.setIdTransactionBuy(buyTx.getIdTransaction());
    return securityTransferJpaRepository.save(transfer);
  }

  /**
   * Reverses a security transfer by finding all transactions via idSecurityTransfer FK, clearing connected references,
   * deleting all transactions, and then deleting the SecurityTransfer record.
   *
   * <p>
   * The four transactions have to be removed with raw JPA rather than through
   * {@code TransactionJpaRepositoryImpl.deleteSingleDoubleTransaction}, because the connected-transaction cycle between
   * the withdrawal and the deposit side has to be broken first. That bypasses the incremental holdings maintenance, so
   * a rebuild is scheduled for the tenant — the same compensation {@link #reverseSecurityAction(Integer)} applies.
   * </p>
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void reverseTransfer(Integer idSecurityTransfer) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Integer idTenant = user.getIdTenant();
    tenantJpaRepository.lockMonitoringTenant(idTenant);

    SecurityTransfer transfer = securityTransferJpaRepository.findById(idSecurityTransfer)
        .orElseThrow(() -> new DataViolationException("id.security.transfer", "gt.security.transfer.not.found", null));

    if (!idTenant.equals(transfer.getIdTenant())) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }

    long postTransferTxCount = transactionJpaRepository.countTransactionsAfterDate(
        transfer.getIdSecurityaccountTarget(), transfer.getSecurity().getIdSecuritycurrency(),
        transfer.getTransferDate().atStartOfDay());
    if (postTransferTxCount > 0) {
      throw new DataViolationException("id.security.transfer", "gt.security.transfer.reverse.has.later.transactions",
          null);
    }

    List<Transaction> transferTransactions = transactionJpaRepository.findByIdSecurityTransfer(idSecurityTransfer);
    assertNoSpinOffEntitlement(transferTransactions);

    // Clear transfer's FK references to transactions first
    transfer.setIdTransactionSell(null);
    transfer.setIdTransactionBuy(null);
    securityTransferJpaRepository.save(transfer);
    securityTransferJpaRepository.flush();

    // Find all transactions referencing this transfer, clear connected refs, then delete
    for (Transaction t : transferTransactions) {
      t.setConnectedIdTransaction(null);
    }
    transactionJpaRepository.saveAll(transferTransactions);
    transactionJpaRepository.flush();
    transactionJpaRepository.deleteAll(transferTransactions);

    securityTransferJpaRepository.delete(transfer);

    // The raw deleteAll above left hold_securityaccount_security, hold_cashaccount_balance and
    // hold_cashaccount_deposit still counting the removed transactions.
    taskDataChangeJpaRepository.save(new TaskDataChange(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now().plusMinutes(1), idTenant, Tenant.class.getSimpleName()));
  }

  private void assertNoSpinOffEntitlement(List<Transaction> transactions) {
    if (transactions.stream().anyMatch(transactionJpaRepository::precedesSpinOffEntitlement)) {
      throw new DataViolationException("units", "gt.transaction.spinoff.entitlement.changed", null);
    }
  }

  /**
   * Validates transfer parameters and resolves all required entities. Returns a TransferContext holding the validated
   * state for use by the transaction creation helpers.
   */
  private TransferContext validateAndPrepareTransfer(SecurityTransfer transfer, Integer idTenant) {
    if (transfer.getSecurity() == null && transfer.getIdSecurity() != null) {
      Security security = securityJpaRepository.findById(transfer.getIdSecurity())
          .orElseThrow(() -> new DataViolationException("id.security", "gt.security.not.found", null));
      transfer.setSecurity(security);
    }

    if (transfer.getSecurity().isMarginInstrument()) {
      throw new DataViolationException("id.security", "gt.security.transfer.margin.not.allowed", null);
    }
    if (transfer.getIdSecurityaccountSource().equals(transfer.getIdSecurityaccountTarget())) {
      throw new DataViolationException("id.securityaccount.target", "gt.security.transfer.same.account", null);
    }

    Securityaccount sourceAccount = securityaccountJpaRepository
        .findByIdSecuritycashAccountAndIdTenant(transfer.getIdSecurityaccountSource(), idTenant);
    Securityaccount targetAccount = securityaccountJpaRepository
        .findByIdSecuritycashAccountAndIdTenant(transfer.getIdSecurityaccountTarget(), idTenant);
    if (sourceAccount == null || targetAccount == null) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }

    Optional<LocalDateTime> lastTxTime = transactionJpaRepository.findMaxTransactionTimeBySecurityaccountAndSecurity(
        transfer.getIdSecurityaccountSource(), transfer.getSecurity().getIdSecuritycurrency());
    if (lastTxTime.isPresent() && !transfer.getTransferDate().isAfter(lastTxTime.get().toLocalDate())) {
      throw new DataViolationException("transfer.date", "gt.security.transfer.date.before.last.transaction",
          new Object[] { lastTxTime.get().toLocalDate() });
    }

    Cashaccount sourceCashaccount = findPreferredCashaccount(sourceAccount, transfer.getSecurity().getCurrency());
    Cashaccount targetCashaccount = findPreferredCashaccount(targetAccount, transfer.getSecurity().getCurrency());

    double closePrice = getAsTradedClose(transfer.getSecurity().getIdSecuritycurrency(), transfer.getTransferDate(),
        "transfer.date", "gt.security.transfer.no.price.on.date");

    String securityCurrency = transfer.getSecurity().getCurrency();
    LocalDate transferDate = transfer.getTransferDate();
    TransferRate sellRate = resolveTransferRate(securityCurrency, sourceCashaccount.getCurrency(), transferDate);
    TransferRate buyRate = resolveTransferRate(securityCurrency, targetCashaccount.getCurrency(), transferDate);
    boolean sameCurrency = sourceCashaccount.getCurrency().equals(targetCashaccount.getCurrency());
    Integer idTransferCurrencypair = sameCurrency ? null
        : findOrCreateCurrencypair(sourceCashaccount.getCurrency(), targetCashaccount.getCurrency())
            .getIdSecuritycurrency();
    SecurityTransferCashAmounts amounts = SecurityTransferCashAmounts.of(transfer.getUnits(), closePrice,
        sellRate.rate(), buyRate.rate(),
        globalparametersService.getPrecisionForCurrency(sourceCashaccount.getCurrency()),
        globalparametersService.getPrecisionForCurrency(targetCashaccount.getCurrency()), sameCurrency);

    return new TransferContext(idTenant, transfer, sourceAccount, targetAccount, sourceCashaccount, targetCashaccount,
        closePrice, sellRate, buyRate, idTransferCurrencypair, amounts);
  }

  /**
   * Resolves the exchange rate of the transfer date from {@code fromCurrency} into {@code toCurrency}. The currency
   * pair is created when it does not exist yet, as a booking entered by hand would do; its history is then loaded
   * before the rate is read.
   *
   * @return the pair and its rate, or a rate without pair when both currencies are equal
   * @throws DataViolationException when GT has no rate of the pair for the transfer date
   */
  private TransferRate resolveTransferRate(String fromCurrency, String toCurrency, LocalDate transferDate) {
    if (fromCurrency.equals(toCurrency)) {
      return new TransferRate(null, null);
    }
    Currencypair currencypair = findOrCreateCurrencypair(fromCurrency, toCurrency);
    Double rate = currencypairJpaRepository.getClosePriceForDate(currencypair, transferDate);
    if (rate == null) {
      throw new DataViolationException("transfer.date", "gt.security.transfer.no.exchange.rate",
          new Object[] { fromCurrency, toCurrency, transferDate });
    }
    return new TransferRate(currencypair.getIdSecuritycurrency(), rate);
  }

  private Currencypair findOrCreateCurrencypair(String fromCurrency, String toCurrency) {
    return currencypairJpaRepository.findOrCreateCurrencypairByFromAndToCurrency(fromCurrency, toCurrency, false);
  }

  /**
   * Finds the preferred cash account in the same portfolio as the security account, preferring one whose currency
   * matches the given preferredCurrency.
   */
  private Cashaccount findPreferredCashaccount(Securityaccount securityaccount, String preferredCurrency) {
    Integer idPortfolio = securityaccount.getPortfolio().getIdPortfolio();
    List<Cashaccount> cashaccounts = cashaccountJpaRepository.findByPortfolio_IdPortfolio(idPortfolio);
    return cashaccounts.stream().filter(ca -> ca.getCurrency().equals(preferredCurrency)).findFirst().orElse(
        cashaccounts.stream().findFirst().orElseThrow(() -> new DataViolationException("id.securityaccount.source",
            "gt.security.transfer.no.cashaccount", null)));
  }

  /**
   * Creates a REDUCE (sell) transaction in the source security account and saves it via saveOnlyAttributes, which
   * enforces closedUntil, trading period, overdraft, units integrity, and adjusts holdings.
   */
  private Transaction createAndSaveSellTransaction(TransferContext ctx, Integer idSecurityTransfer) {
    Transaction sellTx = new Transaction(ctx.sourceAccount.getIdSecuritycashAccount(), ctx.sourceCashaccount,
        ctx.transfer.getSecurity(), ctx.amounts.sellAmount(), ctx.transfer.getUnits(), ctx.closePrice,
        TransactionType.REDUCE, null, null, null, ctx.transfer.getTransferDate().atTime(12, 0), ctx.sellRate.rate(),
        ctx.sellRate.idCurrencypair(), null, null);
    sellTx.setAcceptableRoundingStep(ctx.amounts.sellRoundingDiff());
    sellTx.setIdTenant(ctx.idTenant);
    sellTx.setIdSecurityTransfer(idSecurityTransfer);
    sellTx.setNote("System-Created");
    try {
      return transactionJpaRepository.saveOnlyAttributes(sellTx, null, null);
    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  /**
   * Creates a WITHDRAWAL + DEPOSIT cash account transfer between source and target cashaccounts. Routes through
   * updateCreateCashaccountTransfer which enforces closedUntil on both accounts, validates currency pairs, and adjusts
   * cash holdings.
   */
  private CashAccountTransfer createAndSaveCashTransfer(TransferContext ctx, Integer idSecurityTransfer) {
    LocalDateTime transferTime = ctx.transfer.getTransferDate().atTime(12, 0);

    Transaction withdrawalTx = new Transaction(ctx.sourceCashaccount, -ctx.amounts.sellAmount(),
        TransactionType.WITHDRAWAL, transferTime);
    withdrawalTx.setIdTenant(ctx.idTenant);
    withdrawalTx.setIdSecurityTransfer(idSecurityTransfer);
    withdrawalTx.setNote("System-Created");

    Transaction depositTx = new Transaction(ctx.targetCashaccount, ctx.amounts.buyAmount(), TransactionType.DEPOSIT,
        transferTime);
    depositTx.setIdTenant(ctx.idTenant);
    depositTx.setIdSecurityTransfer(idSecurityTransfer);
    depositTx.setNote("System-Created");

    if (ctx.idTransferCurrencypair != null) {
      withdrawalTx.setCurrencyExRate(ctx.amounts.transferRate());
      withdrawalTx.setIdCurrencypair(ctx.idTransferCurrencypair);
      depositTx.setCurrencyExRate(ctx.amounts.transferRate());
      depositTx.setIdCurrencypair(ctx.idTransferCurrencypair);
    }

    CashAccountTransfer cashTransfer = new CashAccountTransfer(withdrawalTx, depositTx);
    return transactionJpaRepository.updateCreateCashaccountTransfer(cashTransfer, new CashAccountTransfer());
  }

  /**
   * Creates an ACCUMULATE (buy) transaction in the target security account and saves it via saveOnlyAttributes, which
   * enforces closedUntil, trading period, overdraft, units integrity, and adjusts holdings.
   */
  private Transaction createAndSaveBuyTransaction(TransferContext ctx, Integer idSecurityTransfer) {
    Transaction buyTx = new Transaction(ctx.targetAccount.getIdSecuritycashAccount(), ctx.targetCashaccount,
        ctx.transfer.getSecurity(), -ctx.amounts.buyAmount(), ctx.transfer.getUnits(), ctx.closePrice,
        TransactionType.ACCUMULATE, null, null, null, ctx.transfer.getTransferDate().atTime(12, 0), ctx.buyRate.rate(),
        ctx.buyRate.idCurrencypair(), null, null);
    buyTx.setIdTenant(ctx.idTenant);
    buyTx.setIdSecurityTransfer(idSecurityTransfer);
    buyTx.setNote("System-Created");
    try {
      return transactionJpaRepository.saveOnlyAttributes(buyTx, null, null);
    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  /**
   * Determines the price of one old unit at which the ISIN change books its pair, see {@link IsinChangePairPrice}.
   *
   * @param action the ISIN change with old and new security
   * @return the price and its source, empty when the old security has no usable quote and the action no fraction price
   *         in the currency of the old security
   */
  Optional<IsinChangePairPrice> findPairPrice(SecurityAction action) {
    Integer idSecurityOld = action.getSecurityOld().getIdSecuritycurrency();
    LocalDate actionDate = action.getActionDate();
    Historyquote latestQuote = historyquoteJpaRepository
        .findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc(idSecurityOld, actionDate).orElse(null);
    List<Securitysplit> oldSplits = securitysplitJpaRepository
        .findByIdSecuritycurrencyOrderBySplitDateAsc(idSecurityOld);
    return IsinChangePairPrice.resolve(action, SecurityActionTerms.of(action, oldSplits), latestQuote,
        historyquoteJpaRepository.existsByIdSecuritycurrencyAndDateGreaterThan(idSecurityOld, actionDate),
        Securitysplit.calcSplitFatorForFromDate(oldSplits, actionDate), IsinChangePairPrice.sameCurrency(action));
  }

  /**
   * Returns the closing price of a security on the given date, expressed in the share basis that was actually traded on
   * that day.
   * <p>
   * A {@link Historyquote} always holds the connector's current basis: after a split the whole history is reloaded and
   * every older quote is re-based to the new number of shares. {@code transaction.units} on the other hand are never
   * rewritten and stay as traded. {@link Securitysplit#calcSplitFatorForFromDate} returns the product of all splits
   * after the date, which is exactly the factor that bridges the two — the same value that
   * {@code hold_securityaccount_security.split_price_factor} stores. Without it a system SELL/BUY pair generated after
   * a reverse split would be booked at a multiple of the price that belongs to the untouched units.
   * </p>
   *
   * @param idSecuritycurrency the security whose closing price is read
   * @param date               the day of the quote, normally the action or transfer date
   * @param fieldKey           NLS field key of the date property for the error when no quote exists on that day
   * @param messageKey         NLS message key for the error when no quote exists on that day
   * @return the closing price converted to the traded share basis, rounded to
   *         {@code BaseConstants.FID_MAX_FRACTION_DIGITS}
   */
  private double getAsTradedClose(Integer idSecuritycurrency, LocalDate date, String fieldKey, String messageKey) {
    double close = historyquoteJpaRepository.findByIdSecuritycurrencyAndDate(idSecuritycurrency, date)
        .map(Historyquote::getClose).orElseThrow(() -> new DataViolationException(fieldKey, messageKey, null));
    return DataBusinessHelper.round(close * Securitysplit.calcSplitFatorForFromDate(
        securitysplitJpaRepository.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecuritycurrency), date));
  }

  /**
   * Removes the splits of an ISIN-change successor that duplicate the conversion the action itself expresses.
   * <p>
   * The successor usually keeps the ticker symbol of its predecessor, so the split connector delivers the very
   * corporate event that caused the ISIN change as a split of the new security as well. Its own price history starts at
   * the change, therefore a split dated at or before the oldest quote never shaped that history and only converts the
   * generated BUY a second time. The same holds for a split dated a few days after the action date that has the ratio
   * of the ISIN change. The {@link SecurityActionTerms} are the authority for the conversion.
   * </p>
   * <p>
   * Only the successor of an ISIN change is treated this way. For an ordinary security whose connector delivers a
   * shorter history than the tenant's transactions reach back, an old split legitimately still applies.
   * </p>
   *
   * @param action the ISIN change
   * @param terms  its conversion
   */
  private void removeRedundantSuccessorSplits(SecurityAction action, SecurityActionTerms terms) {
    Integer idSecuritycurrency = action.getSecurityNew().getIdSecuritycurrency();
    LocalDate oldestQuoteDate = historyquoteJpaRepository
        .getMinMaxDateByIdSecuritycurrencyIds(List.of(idSecuritycurrency)).stream().findFirst()
        .map(IMinMaxDateHistoryquote::getMinDate).orElse(null);
    List<Securitysplit> redundant = securitysplitJpaRepository
        .findByIdSecuritycurrencyOrderBySplitDateAsc(idSecuritycurrency).stream()
        // Without a history yet, the split import filter in SecuritysplitJpaRepositoryImpl catches older splits later
        .filter(ss -> oldestQuoteDate != null && !ss.getSplitDate().isAfter(oldestQuoteDate)
            || terms.isRepeatedBySuccessorSplit(action, ss))
        .toList();
    if (!redundant.isEmpty()) {
      securitysplitJpaRepository.deleteAll(redundant);
      securityActionHintService.refresh(List.of(idSecuritycurrency));
      // The split affected every tenant holding the successor, not only the one applying the ISIN change.
      taskDataChangeJpaRepository
          .save(new TaskDataChange(TaskTypeExtended.HOLDINGS_SECURITY_REBUILD, TaskDataExecPriority.PRIO_NORMAL,
              LocalDateTime.now().plusMinutes(1), idSecuritycurrency, Security.class.getSimpleName()));
    }
  }

  /**
   * Ends an old security that no securities account holds at the end of the action date, whether it was never traded or
   * every position was sold before: its trading ends on the action date, where the successor begins. Nobody has to
   * apply the ISIN change then, and without the end the old security stayed active, kept being requested under an ISIN
   * its data providers no longer know, and appeared among the instrument defects. An old security still held stays
   * active, because the tenants book its position over to the successor on the action date only when they apply the
   * change. An end that is already earlier is kept. Deleting the ISIN change does not restore the previous end.
   *
   * @param securityOld the old security, managed in the transaction of the ISIN change
   * @param actionDate  the date of the ISIN change
   */
  void endOldSecurityWithoutHoldings(Security securityOld, LocalDate actionDate) {
    LocalDate end = actionDate.isBefore(securityOld.getActiveFromDate()) ? securityOld.getActiveFromDate() : actionDate;
    if (securityOld.getActiveToDate() == null || securityOld.getActiveToDate().isAfter(end)) {
      securityOld.setActiveToDate(end);
      securityJpaRepository.save(securityOld);
      securitycurrencyDefectService.resolveAfterSave(securityOld, Set.of());
    }
  }

  /**
   * Copies the old security as successor when the security lookup proposed none. Connectors and URL extensions are
   * those of the old security, its end only while it can apply to the successor.
   */
  private Security copySecurityWithNewIsin(Security source, String newIsin, LocalDate actionDate) {
    Security copy = new Security();
    copy.setIsin(newIsin);
    copy.setName(SuccessorSecurityProposer.successorName(source.getName()));
    copy.setIssuerCountry(source.getIssuerCountry());
    copy.setCurrency(source.getCurrency());
    copy.setAssetClass(source.getAssetClass());
    copy.setStockexchange(source.getStockexchange());
    copy.setTickerSymbol(source.getTickerSymbol());
    copy.setDenomination(source.getDenomination());
    copy.setActiveFromDate(actionDate);
    copy.setActiveToDate(SuccessorSecurityProposer.successorEnd(source, actionDate, LocalDate.now()));
    copy.setDistributionFrequency(source.getDistributionFrequency());
    copy.setLeverageFactor(source.getLeverageFactor());
    copy.setIdConnectorHistory(source.getIdConnectorHistory());
    copy.setIdConnectorIntra(source.getIdConnectorIntra());
    copy.setIdConnectorDividend(source.getIdConnectorDividend());
    copy.setIdConnectorSplit(source.getIdConnectorSplit());
    copy.setUrlHistoryExtend(source.getUrlHistoryExtend());
    copy.setUrlIntraExtend(source.getUrlIntraExtend());
    copy.setUrlDividendExtend(source.getUrlDividendExtend());
    copy.setUrlSplitExtend(source.getUrlSplitExtend());
    copy.setStockexchangeLink(source.getStockexchangeLink());
    copy.setProductLink(source.getProductLink());
    return copy;
  }

  private Transaction createSecurityTransaction(Integer idTenant, Integer idSecurityaccount,
      Securityaccount securityaccount, Security security, double units, double quotation,
      TransactionType transactionType, LocalDate transactionDate, Integer idSecurityActionApp) {

    double cashAmount;
    if (transactionType == TransactionType.ACCUMULATE) {
      cashAmount = -(units * quotation);
    } else {
      cashAmount = units * quotation;
    }

    Cashaccount cashaccount = findPreferredCashaccount(securityaccount, security.getCurrency());

    Transaction tx = new Transaction(idSecurityaccount, cashaccount, security, cashAmount, units, quotation,
        transactionType, null, null, null, transactionDate.atTime(12, 0), null, null, null, null);
    tx.setIdTenant(idTenant);
    tx.setNote("System-Created");
    if (idSecurityActionApp != null) {
      tx.setIdSecurityActionApp(idSecurityActionApp);
    }
    return tx;
  }

  /**
   * Holds validated state for a security transfer operation, avoiding passing many parameters between helpers.
   */
  private static class TransferContext {
    final Integer idTenant;
    final SecurityTransfer transfer;
    final Securityaccount sourceAccount;
    final Securityaccount targetAccount;
    final Cashaccount sourceCashaccount;
    final Cashaccount targetCashaccount;
    final double closePrice;
    final TransferRate sellRate;
    final TransferRate buyRate;
    final Integer idTransferCurrencypair;
    final SecurityTransferCashAmounts amounts;

    TransferContext(Integer idTenant, SecurityTransfer transfer, Securityaccount sourceAccount,
        Securityaccount targetAccount, Cashaccount sourceCashaccount, Cashaccount targetCashaccount, double closePrice,
        TransferRate sellRate, TransferRate buyRate, Integer idTransferCurrencypair,
        SecurityTransferCashAmounts amounts) {
      this.idTenant = idTenant;
      this.transfer = transfer;
      this.sourceAccount = sourceAccount;
      this.targetAccount = targetAccount;
      this.sourceCashaccount = sourceCashaccount;
      this.targetCashaccount = targetCashaccount;
      this.closePrice = closePrice;
      this.sellRate = sellRate;
      this.buyRate = buyRate;
      this.idTransferCurrencypair = idTransferCurrencypair;
      this.amounts = amounts;
    }
  }

  /**
   * Exchange rate of the transfer date for the conversion of the security value into a cash account currency.
   *
   * @param idCurrencypair the currency pair, {@code null} when no conversion is needed
   * @param rate           the rate of that pair, {@code null} when no conversion is needed
   */
  private record TransferRate(Integer idCurrencypair, Double rate) {
  }
}
