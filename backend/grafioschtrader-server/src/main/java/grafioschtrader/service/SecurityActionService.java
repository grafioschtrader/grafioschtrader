package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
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
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.defect.SecuritycurrencyDefectService;
import grafioschtrader.dto.CashAccountTransfer;
import grafioschtrader.dto.IsinChangeApplyRequestDto;
import grafioschtrader.dto.IsinChangePreviewDto;
import grafioschtrader.dto.MergerApplyRequestDto;
import grafioschtrader.dto.MergerPreviewDto;
import grafioschtrader.dto.SecurityActionTreeData;
import grafioschtrader.dto.SpinOffApplyRequestDto;
import grafioschtrader.dto.SpinOffPreviewDto;
import grafioschtrader.dto.SpinOffWithholdingDto;
import grafioschtrader.dto.SpinOffWithholdingRowDto;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Currencypair;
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
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecurityTransferJpaRepository;
import grafioschtrader.repository.SecurityaccountJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.SecurityActionNotifier.RecordedNotice;
import grafioschtrader.service.SecurityActionSupport.PredecessorTrades;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TransactionType;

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
  private SecuritysplitJpaRepository securitysplitJpaRepository;

  @Autowired
  private SecurityaccountJpaRepository securityaccountJpaRepository;

  @Autowired
  private CashaccountJpaRepository cashaccountJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private SecurityActionSupport securityActionSupport;

  @Autowired
  private SpinOffApplyService spinOffApplyService;

  @Autowired
  private MergerApplyService mergerApplyService;

  @Autowired
  private IsinChangeApplyService isinChangeApplyService;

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

  /** The proposed bookings of an ISIN change for the current tenant. */
  public IsinChangePreviewDto previewIsinChange(Integer idSecurityAction) {
    return isinChangeApplyService.preview(idSecurityAction, currentTenant());
  }

  /**
   * Applies an ISIN change for the current tenant.
   *
   * @param idSecurityAction the ISIN change
   * @param request          the plan version of the confirmed preview
   * @return the application with the price of the pairs and the number of accounts that already had one
   */
  public SecurityActionApplication applyIsinChange(Integer idSecurityAction, IsinChangeApplyRequestDto request) {
    return isinChangeApplyService.apply(idSecurityAction, currentTenant(), request);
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
  BiPredicate<SecurityAction, Integer> affectsByTrades(Integer idTenant, List<SecurityAction> systemActions) {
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
  static Set<Integer> affectedActionIds(List<SecurityAction> systemActions,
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
   * included. An old security that no tenant holds on the action date is ended on that date, see
   * {@link #endOldSecurityWithoutHoldings}. When a tenant holds it on that date but no price for the pair can be found,
   * the returned action is marked with {@link SecurityAction#isPairPriceMissing()}, because applying it would fail
   * until a quote is added.
   *
   * @param action        the ISIN change as the administrator entered it
   * @param idSecurityOld the old security, see {@link #resolveOldSecurity}
   * @param proposal      the successor proposed from the lookup; empty when the old security is to be copied. It is
   *                      ignored when a security with the new ISIN already exists.
   * @param notices       receives what the affected tenants have to be told
   * @return the saved ISIN change
   * @throws Exception when the successor cannot be saved, e.g. because a connector check fails
   */
  @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
  public SecurityAction createSecurityAction(SecurityAction action, Integer idSecurityOld, Optional<Security> proposal,
      Consumer<RecordedNotice> notices) throws Exception {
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
    savedAction.setPairPriceMissing(heldOnActionDate && isinChangeApplyService.findPairPrice(savedAction).isEmpty());
    notices.accept(noticeOf(savedAction, affectedTenantIds));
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
  private static RecordedNotice noticeOf(SecurityAction action, Set<Integer> affectedTenantIds) {
    return new RecordedNotice(
        "ISIN Change: " + action.getIsinOld() + " -> " + action.getIsinNew(), "Security ISIN " + action.getIsinOld()
            + " changed to " + action.getIsinNew() + " on " + action.getActionDate() + ". Apply in Security Actions.",
        affectedTenantIds);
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
   * Applies a spin-off for the current tenant with one decision per entitled securities account. An ISIN change and a
   * merger are refused, because each is confirmed with the preview of its own kind, see {@link #applyIsinChange} and
   * {@link #applyMerger}.
   *
   * @param idSecurityAction the spin-off
   * @param request          the plan version of the confirmed preview and the decisions
   * @return the application with the number of booked and skipped accounts
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public SecurityActionApplication applySecurityAction(Integer idSecurityAction, SpinOffApplyRequestDto request) {
    SecurityAction action = securityActionJpaRepository.findById(idSecurityAction)
        .orElseThrow(() -> new DataViolationException("id.security.action", "gt.security.action.not.found", null));
    if (action.getActionType() != SecurityActionType.SPIN_OFF) {
      throw new DataViolationException("action.type", "gt.security.action.preview.required", null);
    }
    return spinOffApplyService.apply(idSecurityAction, currentTenant(), request);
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
   * Reverses the application of an action for the current tenant, each kind with its own service. A chain is reversed
   * from its last step backwards.
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void reverseSecurityAction(Integer idSecurityAction) {
    Integer idTenant = currentTenant();
    SecurityAction action = securityActionJpaRepository.findById(idSecurityAction)
        .orElseThrow(() -> new DataViolationException("id.security.action", "gt.security.action.not.found", null));
    switch (action.getActionType()) {
    case SPIN_OFF -> spinOffApplyService.reverse(idSecurityAction, idTenant);
    case MERGER -> mergerApplyService.reverse(idSecurityAction, idTenant);
    case ISIN_CHANGE -> isinChangeApplyService.reverse(idSecurityAction, idTenant);
    }
  }

  private static Integer currentTenant() {
    return ((User) SecurityContextHolder.getContext().getAuthentication().getDetails()).getIdTenant();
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
    securityActionSupport.requireNoSpinOffEntitlement(transferTransactions);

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

    double closePrice = isinChangeApplyService.getAsTradedClose(transfer.getSecurity().getIdSecuritycurrency(),
        transfer.getTransferDate(), "transfer.date", "gt.security.transfer.no.price.on.date");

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
