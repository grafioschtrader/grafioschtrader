package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import grafiosch.common.ClientClock;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.UserJpaRepository;
import grafiosch.service.SendMailInternalExternalService;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.dto.SpinOffAllocationProposalDto;
import grafioschtrader.dto.SpinOffAllocationProposalDto.TargetProposal;
import grafioschtrader.dto.SpinOffAllocationRequestDto;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.instrument.lookup.SuccessorSecurityProposer;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpinOffHistoryBasis;
import grafioschtrader.types.SpinOffHistoryBasisOrigin;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
import grafioschtrader.validation.ISINValidator;
import grafioschtrader.validation.ValidCurrencyCodeValidator;

/**
 * Records spin-offs with one to ten target securities, corrects their allocations and derives allocation proposals from
 * historical closes.
 */
@Service
public class SpinOffActionService {
  /** Upper bound of the allotments of one spin-off; it bounds the preview and the number of legs per account. */
  public static final int MAX_ALLOTMENTS = 10;

  private static final Logger LOG = LoggerFactory.getLogger(SpinOffActionService.class);
  private static final double SUM_EPS = 1e-9;

  private final SecurityActionJpaRepository actions;
  private final SecurityActionApplicationJpaRepository applications;
  private final SecurityJpaRepository securities;
  private final TransactionJpaRepository transactions;
  private final HistoryquoteJpaRepository quotes;
  private final SecuritysplitJpaRepository splits;
  private final CurrencypairJpaRepository currencyPairs;
  private final UserJpaRepository users;
  private final SendMailInternalExternalService mail;
  private final SuccessorSecurityProposer proposer;
  private final SpinOffParentRefreshService parentRefresh;

  public SpinOffActionService(SecurityActionJpaRepository actions, SecurityActionApplicationJpaRepository applications,
      SecurityJpaRepository securities, TransactionJpaRepository transactions, HistoryquoteJpaRepository quotes,
      SecuritysplitJpaRepository splits, CurrencypairJpaRepository currencyPairs, UserJpaRepository users,
      SendMailInternalExternalService mail, SuccessorSecurityProposer proposer,
      SpinOffParentRefreshService parentRefresh) {
    this.actions = actions;
    this.applications = applications;
    this.securities = securities;
    this.transactions = transactions;
    this.quotes = quotes;
    this.splits = splits;
    this.currencyPairs = currencyPairs;
    this.users = users;
    this.mail = mail;
    this.proposer = proposer;
    this.parentRefresh = parentRefresh;
  }

  /**
   * Resolves an existing child or proposes it from the lookup before entering the recording transaction. A child
   * selected by instrument id needs no lookup.
   */
  public Security previewChild(Integer parentId, String isin, String currency, LocalDate actionDate, Locale locale) {
    Security parent = findParent(parentId);
    requireActionDate(actionDate);
    if (!StringUtils.hasText(isin) || !new ISINValidator().isValid(isin, null)
        || !new ValidCurrencyCodeValidator().isValid(currency, null)) {
      throw missingChild();
    }
    String currencyCode = currency.strip().toUpperCase(Locale.ROOT);
    Security existing = securities.findByIsinAndCurrency(isin, currencyCode);
    return validateChild(parent,
        existing != null ? existing
            : proposer.proposeSpinOffChild(parent, isin, currencyCode, actionDate, locale)
                .orElseThrow(SpinOffActionService::missingChild));
  }

  /**
   * Checks the targets of a request before any of them is looked up at a provider: their number, that no target occurs
   * twice and that no target is the parent. A target given by id is compared by id, a target to be looked up by ISIN
   * and currency.
   *
   * @param action the spin-off as the administrator entered it
   */
  public void requireDistinctTargets(SecurityAction action) {
    List<SecurityActionAllotment> allotments = action.getAllotments();
    requireAllotmentCount(allotments);
    Security parent = idOf(action.getSecurityOld()) == null ? null
        : securities.findById(idOf(action.getSecurityOld())).orElse(null);
    Set<String> keys = new HashSet<>();
    for (SecurityActionAllotment allotment : allotments) {
      Security child = allotment.getSecurityNew();
      String isin = child != null && child.getIdSecuritycurrency() != null ? child.getIsin() : allotment.getIsinNew();
      String currency = child == null || child.getCurrency() == null ? null
          : child.getCurrency().strip().toUpperCase(Locale.ROOT);
      String key = child != null && child.getIdSecuritycurrency() != null ? "id:" + child.getIdSecuritycurrency()
          : "isin:" + isin + "/" + currency;
      if (!keys.add(key)) {
        throw new DataViolationException("security.new", "gt.security.action.spinoff.child.duplicate",
            new Object[] { label(allotment) });
      }
      if (parent != null && (Objects.equals(idOf(child), parent.getIdSecuritycurrency())
          || Objects.equals(isin, parent.getIsin()) && Objects.equals(currency, parent.getCurrency()))) {
        throw childInvalid(allotment);
      }
    }
  }

  /**
   * Records the spin-off with all its allotments and saves the target instruments proposed by the server-side lookup.
   *
   * @param action           the spin-off as the administrator entered it
   * @param proposalsByIndex the looked up target of each allotment without a saved target, keyed by its index
   * @param admin            the recording administrator
   * @return the saved action
   */
  @Transactional(rollbackFor = Exception.class)
  public SecurityAction record(SecurityAction action, Map<Integer, Security> proposalsByIndex, User admin)
      throws Exception {
    Integer parentId = idOf(action.getSecurityOld());
    // Lock the parent even when the duplicate check has no action row to lock yet.
    Security parent = validateParent(
        parentId == null ? null : securities.findByIdForSecurityAction(parentId).orElse(null));
    requireActionDate(action.getActionDate());
    requireAllotmentCount(action.getAllotments());
    if (actions.findFirstBySecurityOld_IdSecuritycurrencyAndActionDateAndActionType(parentId, action.getActionDate(),
        SecurityActionType.SPIN_OFF.getValue()).isPresent()) {
      throw new DataViolationException("action.date", "gt.security.action.spinoff.duplicate", null);
    }
    List<SecurityActionAllotment> allotments = resolveAllotments(parent, action.getAllotments(), proposalsByIndex,
        List.of());
    validateDistribution(allotments);
    validateNote(action.getNote());

    Set<Integer> tenants = affectedTenants(parentId, action.getActionDate());
    SecurityAction stored = new SecurityAction();
    stored.setActionType(SecurityActionType.SPIN_OFF);
    stored.setSecurityOld(parent);
    stored.setIsinOld(parent.getIsin());
    stored.setActionDate(action.getActionDate());
    stored.setNote(action.getNote());
    stored.setCreatedBy(admin.getIdUser());
    stored.setCreationTime(LocalDateTime.now().withNano(0));
    stored.setAffectedCount(tenants.size());
    stored.setHistoryBasis(SpinOffHistoryBasis.UNDETERMINED);
    stored.setAllotments(allotments);
    SecurityAction saved = actions.save(stored);
    notifyTenants(saved, admin.getIdUser(), tenants);
    parentRefresh.enqueue(parentId);
    return saved;
  }

  /**
   * Returns the allocation of every target using the first day in the eleven-day window on which the parent and all
   * targets have a close and every exchange rate from a target's to the parent's currency is known. A day on which one
   * of the rates is missing is skipped as a whole, because all targets use the same day.
   */
  @Transactional(readOnly = true)
  public SpinOffAllocationProposalDto proposeAllocation(SpinOffAllocationRequestDto request) {
    Security parent = findParent(request.idSecurityOld());
    LocalDate actionDate = request.actionDate();
    requireActionDate(actionDate);
    List<SpinOffAllocationRequestDto.Target> targets = request.targets() == null ? List.of() : request.targets();
    if (targets.isEmpty()) {
      throw missingChild();
    }
    if (targets.size() > MAX_ALLOTMENTS) {
      throw tooMany();
    }
    Map<Integer, Security> children = new LinkedHashMap<>();
    for (SpinOffAllocationRequestDto.Target target : targets) {
      Security child = validateChild(parent, securities.findById(target.idSecurityNew()).orElse(null));
      requireRatio(target.fromFactor(), target.toFactor(), child.getIsin() + " " + child.getName());
      if (children.put(child.getIdSecuritycurrency(), child) != null) {
        throw new DataViolationException("security.new", "gt.security.action.spinoff.child.duplicate",
            new Object[] { child.getIsin() + " " + child.getName() });
      }
    }
    requireLaterHistoryDetermined(actions, parent.getIdSecuritycurrency(), children.keySet(), actionDate);
    LocalDate endDate = actionDate.plusDays(10);
    Map<Integer, Map<LocalDate, Double>> childCloses = new HashMap<>();
    for (Integer childId : children.keySet()) {
      Map<LocalDate, Double> closes = new HashMap<>();
      quotes.findByIdSecuritycurrencyAndDateBetweenOrderByDate(childId, actionDate, endDate).stream()
          .filter(q -> positive(q.getClose())).forEach(q -> closes.put(q.getDate(), q.getClose()));
      childCloses.put(childId, closes);
    }
    Integer parentId = parent.getIdSecuritycurrency();
    for (Historyquote quote : quotes.findByIdSecuritycurrencyAndDateBetweenOrderByDate(parentId, actionDate, endDate)) {
      if (positive(quote.getClose())) {
        SpinOffAllocationProposalDto proposal = proposalOnDay(parent, quote, targets, children, childCloses,
            actionDate);
        if (proposal != null) {
          return proposal;
        }
      }
    }
    return new SpinOffAllocationProposalDto(null, null,
        targets.stream().map(t -> new TargetProposal(t.idSecurityNew(), null, null, null)).toList());
  }

  /**
   * The proposal of one closing day of the parent, null when a target has no close or no exchange rate that day.
   * {@code v_k = toFactor_k / fromFactor_k * Z_k * fx_k} and {@code q_k = v_k / (P + sum v_j)}.
   */
  private SpinOffAllocationProposalDto proposalOnDay(Security parent, Historyquote parentQuote,
      List<SpinOffAllocationRequestDto.Target> targets, Map<Integer, Security> children,
      Map<Integer, Map<LocalDate, Double>> childCloses, LocalDate actionDate) {
    LocalDate day = parentQuote.getDate();
    double parentPrice = parentQuote.getClose() * splitFactor(parent.getIdSecuritycurrency(), actionDate);
    double[] closes = new double[targets.size()];
    double[] rates = new double[targets.size()];
    double[] values = new double[targets.size()];
    double total = parentPrice;
    for (int i = 0; i < targets.size(); i++) {
      SpinOffAllocationRequestDto.Target target = targets.get(i);
      Double close = childCloses.get(target.idSecurityNew()).get(day);
      Double fx = close == null ? null
          : childToParentRate(children.get(target.idSecurityNew()).getCurrency(), parent.getCurrency(), day);
      if (fx == null) {
        return null;
      }
      closes[i] = close * splitFactor(target.idSecurityNew(), actionDate);
      rates[i] = fx;
      values[i] = (double) target.toFactor() / target.fromFactor() * closes[i] * fx;
      total += values[i];
    }
    List<TargetProposal> proposals = new ArrayList<>();
    for (int i = 0; i < targets.size(); i++) {
      proposals.add(new TargetProposal(targets.get(i).idSecurityNew(), closes[i], rates[i], values[i] / total));
    }
    return new SpinOffAllocationProposalDto(day, parentPrice, proposals);
  }

  /**
   * Refuses pricing the legs of a spin-off while a later spin-off of its parent or of one of its targets has not
   * decided whether the history source is adjusted for it. Such a source may have divided the closes from the action
   * date on, which the legs and the allocation proposal read.
   *
   * @param actions    the action repository
   * @param parentId   the parent of the spin-off
   * @param childIds   the targets of the spin-off
   * @param actionDate the action date of the spin-off
   */
  static void requireLaterHistoryDetermined(SecurityActionJpaRepository actions, Integer parentId,
      Collection<Integer> childIds, LocalDate actionDate) {
    List<Integer> ids = Stream.concat(Stream.of(parentId), childIds.stream()).toList();
    if (actions.existsLaterSpinOffWithUndeterminedHistory(ids, actionDate)) {
      throw new DataViolationException("action.date", "gt.security.action.spinoff.history.undetermined", null);
    }
  }

  /**
   * Corrects a spin-off. Parent and ex-date never change. Without an active application the targets may be added,
   * removed or given another ratio; with one only the allocations, sources, German treatments, the note and the history
   * basis may change, and the allotments must match the stored ones by id, target and ratio. The whole distribution is
   * validated again. Because applications carry no allocation of their own, a correction reaches every active
   * application at its next evaluation. A changed history basis enqueues the parent refresh.
   *
   * @param id               the action
   * @param request          the corrected action
   * @param proposalsByIndex the looked up target of each new allotment without a saved target, keyed by its index
   * @return the corrected action
   */
  @Transactional(rollbackFor = Exception.class)
  public SecurityAction correct(Integer id, SecurityAction request, Map<Integer, Security> proposalsByIndex)
      throws Exception {
    SecurityAction stored = actions.findByIdForUpdate(id)
        .orElseThrow(() -> new DataViolationException("id.security.action", "gt.security.action.not.found", null));
    if (stored.getActionType() != SecurityActionType.SPIN_OFF || !sameIdentity(stored, request)) {
      throw immutable();
    }
    List<SecurityActionAllotment> requested = request.getAllotments();
    requireAllotmentCount(requested);
    List<AllotmentState> before = stored.getAllotments().stream().map(AllotmentState::of).toList();
    if (applications.findBySecurityAction_IdSecurityActionAndReversedFalse(id).isEmpty()) {
      stored.setAllotments(
          resolveAllotments(stored.getSecurityOld(), requested, proposalsByIndex, stored.getAllotments()));
    } else {
      correctAllocationsOnly(stored, requested);
    }
    validateDistribution(stored.getAllotments());
    String note = appendLines(request.getNote(),
        describeAllotmentChanges(before, stored.getAllotments().stream().map(AllotmentState::of).toList()));
    String historyChange = takeOverHistoryBasis(stored, request);
    note = appendLines(note, historyChange == null ? List.of() : List.of(historyChange));
    validateNote(note);
    stored.setNote(note);
    if (historyChange != null) {
      parentRefresh.enqueue(idOf(stored.getSecurityOld()));
    }
    return stored;
  }

  /**
   * Takes over the allocation fields of the requested allotments while an application is active. Count, ids, targets
   * and ratios must equal the stored allotments, because the booked legs depend on them.
   */
  private static void correctAllocationsOnly(SecurityAction stored, List<SecurityActionAllotment> requested) {
    if (requested.size() != stored.getAllotments().size()) {
      throw immutable();
    }
    Map<Integer, SecurityActionAllotment> storedById = stored.getAllotments().stream()
        .collect(Collectors.toMap(SecurityActionAllotment::getIdSecurityActionAllotment, a -> a));
    Set<Integer> seen = new HashSet<>();
    for (SecurityActionAllotment request : requested) {
      SecurityActionAllotment target = request.getIdSecurityActionAllotment() == null ? null
          : storedById.get(request.getIdSecurityActionAllotment());
      if (target == null || !seen.add(target.getIdSecurityActionAllotment())
          || !Objects.equals(target.getIdSecurityNew(), request.getIdSecurityNew())
          || !Objects.equals(target.getFromFactor(), request.getFromFactor())
          || !Objects.equals(target.getToFactor(), request.getToFactor())) {
        throw immutable();
      }
      copyAllocation(request, target);
    }
  }

  /**
   * Resolves the targets of the requested allotments and returns the allotments to store. A requested allotment with
   * the id of a stored one, or without an id but with the target of a stored one that is not requested otherwise,
   * reuses the stored entity, so that orphan removal and the unique key on action and target do not collide.
   */
  private List<SecurityActionAllotment> resolveAllotments(Security parent, List<SecurityActionAllotment> requested,
      Map<Integer, Security> proposalsByIndex, List<SecurityActionAllotment> stored) throws Exception {
    Map<Integer, SecurityActionAllotment> storedById = new HashMap<>();
    stored.forEach(a -> storedById.put(a.getIdSecurityActionAllotment(), a));
    Set<Integer> requestedIds = requested.stream().map(SecurityActionAllotment::getIdSecurityActionAllotment)
        .filter(Objects::nonNull).collect(Collectors.toSet());
    List<SecurityActionAllotment> result = new ArrayList<>();
    Set<Integer> targets = new HashSet<>();
    for (int i = 0; i < requested.size(); i++) {
      SecurityActionAllotment request = requested.get(i);
      requireRatio(request.getFromFactor(), request.getToFactor(), label(request));
      Security child = resolveChild(parent, request, proposalsByIndex == null ? null : proposalsByIndex.get(i));
      if (!targets.add(child.getIdSecuritycurrency())) {
        throw new DataViolationException("security.new", "gt.security.action.spinoff.child.duplicate",
            new Object[] { child.getIsin() + " " + child.getName() });
      }
      SecurityActionAllotment allotment = request.getIdSecurityActionAllotment() != null
          ? storedById.get(request.getIdSecurityActionAllotment())
          : stored.stream().filter(a -> !requestedIds.contains(a.getIdSecurityActionAllotment())
              && Objects.equals(a.getIdSecurityNew(), child.getIdSecuritycurrency())).findFirst().orElse(null);
      if (allotment == null) {
        allotment = new SecurityActionAllotment();
      }
      allotment.setSecurityNew(child);
      allotment.setIsinNew(child.getIsin());
      allotment.setFromFactor(request.getFromFactor());
      allotment.setToFactor(request.getToFactor());
      copyAllocation(request, allotment);
      result.add(allotment);
    }
    return result;
  }

  /** The saved target of an allotment, or its looked up proposal, saved now unless the instrument exists already. */
  private Security resolveChild(Security parent, SecurityActionAllotment request, Security proposal) throws Exception {
    Integer childId = idOf(request.getSecurityNew());
    Security child = childId == null ? null
        : securities.findById(childId).orElseThrow(SpinOffActionService::missingChild);
    if (child == null && proposal != null) {
      child = securities.findByIsinAndCurrency(proposal.getIsin(), proposal.getCurrency());
      if (child == null) {
        child = securities.saveOnlyAttributes(validateChild(parent, proposal), null, Set.of());
      }
    }
    return validateChild(parent, child);
  }

  /**
   * Validates the allocations of all allotments of one action. Each economic allocation lies strictly between 0 and 1
   * and their sum stays below 1, so the parent keeps a positive cost. Each German treatment is set; a German allocation
   * is allowed only with a treatment that splits the cost, and the German allocations of the cost-splitting targets
   * also sum to less than 1. A taxable distribution and a zero cost basis consume no German cost of the parent.
   */
  static void validateDistribution(List<SecurityActionAllotment> allotments) {
    double sum = 0;
    double sumDe = 0;
    for (SecurityActionAllotment allotment : allotments) {
      Object[] target = { label(allotment) };
      if (!isAllocation(allotment.getCostAllocation())) {
        throw new DataViolationException("cost.allocation", "gt.security.action.spinoff.allocation.invalid", target);
      }
      SpinOffTaxTreatmentDe treatment = allotment.getTaxTreatmentDe();
      if (treatment == null) {
        throw new DataViolationException("tax.treatment.de", "gt.security.action.spinoff.tax.required", target);
      }
      if (allotment.getCostAllocationDe() != null) {
        if (!treatment.splitsCost()) {
          throw new DataViolationException("cost.allocation.de", "gt.security.action.spinoff.allocation.de.unused",
              target);
        }
        if (!isAllocation(allotment.getCostAllocationDe())) {
          throw new DataViolationException("cost.allocation.de", "gt.security.action.spinoff.allocation.invalid",
              target);
        }
      }
      if (allotment.getCostAllocationSource() != null && allotment.getCostAllocationSource().length() > 255) {
        throw new DataViolationException("cost.allocation.source", "gt.security.action.spinoff.source.too.long",
            target);
      }
      sum += allotment.getCostAllocation();
      sumDe += treatment.splitsCost() ? allotment.getEffectiveCostAllocationDe() : 0;
    }
    if (sum >= 1 - SUM_EPS || sumDe >= 1 - SUM_EPS) {
      throw new DataViolationException("cost.allocation", "gt.security.action.spinoff.allocation.sum", null);
    }
  }

  /**
   * Takes over the history basis of the request. A request with origin {@code ADMINISTRATOR} sets the basis, which must
   * be {@code UNADJUSTED}, or {@code ADJUSTED} with a factor above 1; a request with another origin while the stored
   * basis was set by the administrator returns it to the automatic decision. Any other request leaves the basis alone.
   *
   * @return the note line describing the change, null when nothing changed
   */
  private static String takeOverHistoryBasis(SecurityAction stored, SecurityAction request) {
    boolean requestAdmin = request.getHistoryBasisOrigin() == SpinOffHistoryBasisOrigin.ADMINISTRATOR;
    boolean storedAdmin = stored.getHistoryBasisOrigin() == SpinOffHistoryBasisOrigin.ADMINISTRATOR;
    String before = describeHistoryBasis(stored);
    if (requestAdmin) {
      SpinOffHistoryBasis basis = request.getHistoryBasis();
      Double factor = basis == SpinOffHistoryBasis.ADJUSTED ? request.getHistoryFactor() : null;
      boolean valid = basis == SpinOffHistoryBasis.UNADJUSTED
          || basis == SpinOffHistoryBasis.ADJUSTED && factor != null && factor > 1.0 && Double.isFinite(factor);
      if (!valid) {
        throw new DataViolationException("history.factor", "gt.security.action.spinoff.history.factor", null);
      }
      if (storedAdmin && stored.getHistoryBasis() == basis && Objects.equals(stored.getHistoryFactor(), factor)) {
        return null;
      }
      Security parent = stored.getSecurityOld();
      stored.setHistoryBasis(basis);
      stored.setHistoryFactor(factor);
      stored.setHistoryBasisOrigin(SpinOffHistoryBasisOrigin.ADMINISTRATOR);
      stored.setHistoryConnector(parent.getIdConnectorHistory());
      stored.setHistoryUrlExtend(parent.getUrlHistoryExtend());
      stored.setHistoryBasisApplied(false);
    } else if (storedAdmin) {
      stored.setHistoryBasis(SpinOffHistoryBasis.UNDETERMINED);
      stored.setHistoryFactor(null);
      stored.setHistoryBasisOrigin(null);
      stored.setHistoryBasisApplied(false);
    } else {
      return null;
    }
    return "%s: history %s -> %s".formatted(ClientClock.today(), before, describeHistoryBasis(stored));
  }

  /** The fields of an allotment that the change protocol of the note compares. */
  private record AllotmentState(Integer target, String isin, Integer fromFactor, Integer toFactor, Double allocation,
      String source, SpinOffTaxTreatmentDe treatment, Double allocationDe) {
    static AllotmentState of(SecurityActionAllotment a) {
      return new AllotmentState(a.getIdSecurityNew(), a.getIsinNew(), a.getFromFactor(), a.getToFactor(),
          a.getCostAllocation(), a.getCostAllocationSource(), a.getTaxTreatmentDe(), a.getCostAllocationDe());
    }
  }

  /**
   * Describes the changed allotments, one note line per allotment with its ISIN in front and only the changed parts.
   * The source is not repeated, because it is stored in its own field and would fill the note after a few corrections.
   *
   * @return the note lines, empty when nothing changed
   */
  static List<String> describeAllotmentChanges(List<AllotmentState> before, List<AllotmentState> after) {
    String prefix = ClientClock.today() + ": ";
    Map<Integer, AllotmentState> beforeByTarget = new HashMap<>();
    before.forEach(b -> beforeByTarget.put(b.target(), b));
    List<String> lines = new ArrayList<>();
    for (AllotmentState now : after) {
      AllotmentState old = beforeByTarget.remove(now.target());
      if (old == null) {
        lines.add(prefix + now.isin() + " added");
        continue;
      }
      List<String> changes = new ArrayList<>();
      if (!Objects.equals(old.fromFactor(), now.fromFactor()) || !Objects.equals(old.toFactor(), now.toFactor())) {
        changes
            .add("ratio %s:%s -> %s:%s".formatted(old.fromFactor(), old.toFactor(), now.fromFactor(), now.toFactor()));
      }
      if (!Objects.equals(old.allocation(), now.allocation())) {
        changes.add("allocation %s -> %s".formatted(old.allocation(), now.allocation()));
      }
      if (old.treatment() != now.treatment()) {
        changes.add("DE %s -> %s".formatted(old.treatment(), now.treatment()));
      }
      if (!Objects.equals(old.allocationDe(), now.allocationDe())) {
        changes.add("DE allocation %s -> %s".formatted(old.allocationDe(), now.allocationDe()));
      }
      if (!Objects.equals(old.source(), now.source())) {
        changes.add("source changed");
      }
      if (!changes.isEmpty()) {
        lines.add(prefix + now.isin() + " " + String.join(", ", changes));
      }
    }
    beforeByTarget.values().forEach(old -> lines.add(prefix + old.isin() + " removed"));
    return lines;
  }

  private static String appendLines(String note, List<String> lines) {
    String result = note;
    for (String line : lines) {
      result = StringUtils.hasText(result) ? result + "\n" + line : line;
    }
    return result;
  }

  private static String describeHistoryBasis(SecurityAction action) {
    String basis = Objects.toString(action.getHistoryBasis(), SpinOffHistoryBasis.UNDETERMINED.name());
    return action.getHistoryFactor() == null ? basis : basis + " " + action.getHistoryFactor();
  }

  private static boolean sameIdentity(SecurityAction stored, SecurityAction request) {
    return Objects.equals(stored.getIdSecurityAction(), request.getIdSecurityAction())
        && stored.getActionType() == request.getActionType()
        && Objects.equals(idOf(stored.getSecurityOld()), idOf(request.getSecurityOld()))
        && Objects.equals(stored.getIsinOld(), request.getIsinOld())
        && Objects.equals(stored.getActionDate(), request.getActionDate())
        && Objects.equals(stored.getCreatedBy(), request.getCreatedBy())
        && Objects.equals(stored.getCreationTime(), request.getCreationTime())
        && stored.getAffectedCount() == request.getAffectedCount()
        && stored.getAppliedCount() == request.getAppliedCount();
  }

  private static void copyAllocation(SecurityActionAllotment source, SecurityActionAllotment target) {
    target.setCostAllocation(source.getCostAllocation());
    target.setCostAllocationSource(source.getCostAllocationSource());
    target.setTaxTreatmentDe(source.getTaxTreatmentDe());
    target.setCostAllocationDe(source.getCostAllocationDe());
  }

  private static void requireAllotmentCount(List<SecurityActionAllotment> allotments) {
    if (allotments == null || allotments.isEmpty()) {
      throw missingChild();
    }
    if (allotments.size() > MAX_ALLOTMENTS) {
      throw tooMany();
    }
  }

  private static void validateNote(String note) {
    if (note != null && note.length() > 4000) {
      throw new DataViolationException("note", "gt.security.action.spinoff.note.too.long", null);
    }
  }

  private static void requireActionDate(LocalDate date) {
    if (date == null) {
      throw new DataViolationException("action.date", "gt.security.action.spinoff.date.required", null);
    }
  }

  private static void requireRatio(Integer from, Integer to, String target) {
    if (from == null || to == null || from <= 0 || to <= 0) {
      throw new DataViolationException("from.factor", "gt.security.action.spinoff.ratio.required",
          new Object[] { target });
    }
  }

  /** ISIN and name of the target of an allotment for error messages, as far as they are known. */
  private static String label(SecurityActionAllotment allotment) {
    Security child = allotment.getSecurityNew();
    String isin = child != null && child.getIsin() != null ? child.getIsin() : allotment.getIsinNew();
    String name = child == null ? null : child.getName();
    return Stream.of(isin, name).filter(StringUtils::hasText).collect(Collectors.joining(" "));
  }

  private static boolean isAllocation(Double value) {
    return value != null && value > 0 && value < 1;
  }

  private static boolean positive(Double value) {
    return value != null && value > 0 && Double.isFinite(value);
  }

  private Security findParent(Integer id) {
    return validateParent(id == null ? null : securities.findById(id).orElse(null));
  }

  private static Security validateParent(Security parent) {
    if (!isEquity(parent) || parent.isMarginInstrument()) {
      throw new DataViolationException("security.old", "gt.security.action.spinoff.parent.invalid", null);
    }
    return parent;
  }

  private static Security validateChild(Security parent, Security child) {
    if (child == null) {
      throw missingChild();
    }
    if (!isEquity(child) || Objects.equals(idOf(parent), idOf(child))) {
      throw new DataViolationException("security.new", "gt.security.action.spinoff.child.invalid", new Object[] {
          Stream.of(child.getIsin(), child.getName()).filter(StringUtils::hasText).collect(Collectors.joining(" ")) });
    }
    return child;
  }

  private static DataViolationException childInvalid(SecurityActionAllotment allotment) {
    return new DataViolationException("security.new", "gt.security.action.spinoff.child.invalid",
        new Object[] { label(allotment) });
  }

  private static boolean isEquity(Security security) {
    return security != null && StringUtils.hasText(security.getIsin()) && security.getAssetClass() != null
        && security.getAssetClass().getCategoryType() == AssetclassType.EQUITIES;
  }

  private static Integer idOf(Security security) {
    return security == null ? null : security.getIdSecuritycurrency();
  }

  private static DataViolationException missingChild() {
    return new DataViolationException("security.new", "gt.security.action.spinoff.child.missing", null);
  }

  private static DataViolationException tooMany() {
    return new DataViolationException("security.new", "gt.security.action.spinoff.too.many",
        new Object[] { MAX_ALLOTMENTS });
  }

  private static DataViolationException immutable() {
    return new DataViolationException("id.security.action", "gt.security.action.immutable", null);
  }

  private double splitFactor(Integer id, LocalDate actionDate) {
    return Securitysplit.calcSplitFatorForFromDate(splits.findByIdSecuritycurrencyOrderBySplitDateAsc(id), actionDate);
  }

  private Double childToParentRate(String child, String parent, LocalDate date) {
    if (child.equals(parent)) {
      return 1.0;
    }
    for (var pair : currencyPairs.findByFromCurrencyAndToCurrencyOrToCurrencyAndFromCurrency(child, parent)) {
      Double close = currencyPairs.getHistoricalClosePriceForDate(pair, date);
      if (positive(close)) {
        return DataBusinessHelper.divideMultiplyExchangeRate(1, close, child, parent,
            !child.equals(pair.getFromCurrency()));
      }
    }
    return null;
  }

  private record Account(Integer tenant, Integer securityAccount) {
  }

  private Set<Integer> affectedTenants(Integer parentId, LocalDate actionDate) {
    List<Securitysplit> parentSplits = splits.findByIdSecuritycurrencyOrderBySplitDateAsc(parentId);
    double actionFactor = Securitysplit.calcSplitFatorForFromDate(parentSplits, actionDate);
    Map<Account, Double> units = new HashMap<>();
    for (var trade : transactions.findBySecurity_idSecuritycurrencyAndTransactionTimeBefore(parentId,
        actionDate.atStartOfDay())) {
      int sign = switch (trade.getTransactionType()) {
      case ACCUMULATE -> 1;
      case REDUCE -> -1;
      default -> 0;
      };
      if (sign != 0 && trade.getIdSecurityaccount() != null) {
        double factor = Securitysplit.calcSplitFatorForFromDate(parentSplits, trade.getTransactionDate());
        units.merge(new Account(trade.getIdTenant(), trade.getIdSecurityaccount()),
            sign * trade.getUnits() * factor / actionFactor, Double::sum);
      }
    }
    return units.entrySet().stream().filter(entry -> DataBusinessHelper.round(entry.getValue()) > 0)
        .map(entry -> entry.getKey().tenant()).collect(Collectors.toSet());
  }

  private void notifyTenants(SecurityAction action, Integer adminId, Set<Integer> tenants) {
    String subject = "Spin-off: " + action.getIsinOld() + " -> "
        + action.getAllotments().stream().map(SecurityActionAllotment::getIsinNew).collect(Collectors.joining(", "));
    String ratios = action.getAllotments().stream()
        .map(a -> "%s %d : %d".formatted(a.getIsinNew(), a.getFromFactor(), a.getToFactor()))
        .collect(Collectors.joining("; "));
    String body = "Spin-off on %s. Parent units : target units = %s.".formatted(action.getActionDate(), ratios);
    for (Integer tenant : tenants) {
      try {
        users.findByIdTenant(tenant).ifPresent(user -> mail.sendInternalMail(adminId, user.getIdUser(), subject, body));
      } catch (RuntimeException e) {
        LOG.warn("Could not send spin-off notification to tenant {}", tenant, e);
      }
    }
  }
}
