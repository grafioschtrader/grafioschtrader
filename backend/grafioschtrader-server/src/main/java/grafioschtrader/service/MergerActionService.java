package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.UserJpaRepository;
import grafiosch.service.SendMailInternalExternalService;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.instrument.lookup.SuccessorSecurityProposer;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.types.MergerTaxTreatmentDe;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.validation.ISINValidator;
import grafioschtrader.validation.ValidCurrencyCodeValidator;

/**
 * Records and corrects mergers. A merger exchanges every unit of the old security for a cash amount, for successor
 * units at a fixed ratio, or for both. The successor is an existing instrument or the one the server-side lookup
 * proposes, which is looked up before the recording transaction and saved inside it.
 */
@Service
public class MergerActionService {
  private static final Logger LOG = LoggerFactory.getLogger(MergerActionService.class);
  private static final int MAX_NOTE_LENGTH = 4000;

  private final SecurityActionJpaRepository actions;
  private final SecurityActionApplicationJpaRepository applications;
  private final SecurityJpaRepository securities;
  private final HistoryquoteJpaRepository quotes;
  private final UserJpaRepository users;
  private final SendMailInternalExternalService mail;
  private final SuccessorSecurityProposer proposer;
  private final SecurityActionSupport support;
  private final SecurityActionService securityActionService;
  private final SecurityActionHintService hintService;

  public MergerActionService(SecurityActionJpaRepository actions, SecurityActionApplicationJpaRepository applications,
      SecurityJpaRepository securities, HistoryquoteJpaRepository quotes, UserJpaRepository users,
      SendMailInternalExternalService mail, SuccessorSecurityProposer proposer, SecurityActionSupport support,
      SecurityActionService securityActionService, SecurityActionHintService hintService) {
    this.actions = actions;
    this.applications = applications;
    this.securities = securities;
    this.quotes = quotes;
    this.users = users;
    this.mail = mail;
    this.proposer = proposer;
    this.support = support;
    this.securityActionService = securityActionService;
    this.hintService = hintService;
  }

  /**
   * Resolves the successor of a request that names it by ISIN and currency, before the recording transaction: the
   * existing instrument or the proposal of the lookup. A successor chosen by id and a merger in cash only need no
   * lookup.
   *
   * @param action the merger as the administrator entered it
   * @param locale the language for the links of a proposal
   * @return the existing or proposed successor, null when nothing has to be looked up
   */
  public Security lookUpSuccessor(SecurityAction action, Locale locale) {
    Security requested = action.getSecurityNew();
    if (idOf(requested) != null || !StringUtils.hasText(action.getIsinNew())) {
      return null;
    }
    String currency = requested == null ? null : requested.getCurrency();
    if (!new ISINValidator().isValid(action.getIsinNew(), null)
        || !new ValidCurrencyCodeValidator().isValid(currency, null)) {
      throw successorNotFound();
    }
    String isin = action.getIsinNew().strip();
    String currencyCode = currency.strip().toUpperCase(Locale.ROOT);
    Security existing = securities.findByIsinAndCurrency(isin, currencyCode);
    if (existing != null) {
      return existing;
    }
    Security old = idOf(action.getSecurityOld()) == null ? null
        : securities.findById(idOf(action.getSecurityOld())).orElse(null);
    if (old == null || action.getActionDate() == null) {
      throw new DataViolationException("isin.old", "gt.security.action.merger.old.missing", null);
    }
    return proposer.proposeSpinOffChild(old, isin, currencyCode, action.getActionDate(), locale)
        .orElseThrow(MergerActionService::successorNotFound);
  }

  /**
   * Records a merger. The old security is locked first, so that two concurrent recordings cannot both pass the check
   * against a second successor. The concerned tenants receive an internal message; when no tenant holds the old
   * security, it ends on the action date.
   *
   * @param action   the merger as the administrator entered it
   * @param proposal the successor resolved by {@link #lookUpSuccessor}, null when the request names it by id or has
   *                 none
   * @param admin    the recording administrator
   * @return the saved merger, flagged when a concerned tenant cannot apply it yet for lack of a successor close
   */
  @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
  public SecurityAction record(SecurityAction action, Security proposal, User admin) throws Exception {
    Integer oldId = idOf(action.getSecurityOld());
    Security old = oldId == null ? null : securities.findByIdForSecurityAction(oldId).orElse(null);
    if (old == null) {
      throw new DataViolationException("isin.old", "gt.security.action.merger.old.missing", null);
    }
    requireActionDate(action.getActionDate());
    SecurityActionSupport.requireNamedOldSecurity(old, action.getIsinOld());
    support.requireNoSuccessor(old);
    Security successor = resolveSuccessor(old, action, proposal);
    validateTerms(action, successor);

    SecurityAction stored = new SecurityAction();
    stored.setActionType(SecurityActionType.MERGER);
    stored.setSecurityOld(old);
    stored.setIsinOld(old.getIsin());
    stored.setCreatedBy(admin.getIdUser());
    stored.setCreationTime(LocalDateTime.now().withNano(0));
    copyTerms(action, successor, stored);
    Set<Integer> tenants = support.affectedTenants(oldId, stored.getActionDate());
    stored.setAffectedCount(tenants.size());
    SecurityAction saved = actions.save(stored);
    if (tenants.isEmpty()) {
      securityActionService.endOldSecurityWithoutHoldings(old, saved.getActionDate());
    } else {
      notifyTenants(saved, admin.getIdUser(), tenants);
      saved.setPairPriceMissing(successor != null && MergerApplyService
          .firstValidClose(quotes, successor.getIdSecuritycurrency(), saved.getActionDate()).isEmpty());
    }
    hintService.refresh(List.of(oldId));
    return saved;
  }

  /**
   * Corrects a merger. The type and the old security never change. Without an active application every term may change
   * under the rules of recording; afterwards only the German tax treatment and the note may, because the tax help reads
   * the treatment on every calculation and no booking depends on it.
   *
   * @param id       the merger
   * @param request  the corrected merger
   * @param proposal the successor resolved by {@link #lookUpSuccessor}, null when the request names it by id or has
   *                 none
   * @return the corrected merger
   */
  @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
  public SecurityAction correct(Integer id, SecurityAction request, Security proposal) throws Exception {
    SecurityAction stored = actions.findByIdForUpdate(id)
        .orElseThrow(() -> new DataViolationException("id.security.action", "gt.security.action.not.found", null));
    if (stored.getActionType() != SecurityActionType.MERGER
        || !Objects.equals(idOf(request.getSecurityOld()), idOf(stored.getSecurityOld()))) {
      throw immutable();
    }
    requireActionDate(request.getActionDate());
    List<SecurityActionApplication> active = applications.findBySecurityAction_IdSecurityActionAndReversedFalse(id);
    if (!active.isEmpty()) {
      if (proposal != null || !sameTerms(stored, request)) {
        throw support.protectedByApplications(active, immutable());
      }
      validateNote(request.getNote());
      stored.setNote(request.getNote());
      if (stored.getSecurityNew() != null) {
        stored.setMergerTaxTreatmentDe(treatment(request.getMergerTaxTreatmentDe()));
      }
      return actions.save(stored);
    }
    Security successor = resolveSuccessor(stored.getSecurityOld(), request, proposal);
    validateTerms(request, successor);
    copyTerms(request, successor, stored);
    stored.setAffectedCount(
        support.affectedTenants(stored.getSecurityOld().getIdSecuritycurrency(), stored.getActionDate()).size());
    SecurityAction saved = actions.save(stored);
    hintService.refresh(List.of(stored.getSecurityOld().getIdSecuritycurrency()));
    return saved;
  }

  /** Whether a request keeps every term that the bookings of an applied merger depend on. */
  private static boolean sameTerms(SecurityAction stored, SecurityAction request) {
    return Objects.equals(stored.getActionDate(), request.getActionDate())
        && Objects.equals(idOf(stored.getSecurityNew()), idOf(request.getSecurityNew()))
        && Objects.equals(stored.getFromFactor(), request.getFromFactor())
        && Objects.equals(stored.getToFactor(), request.getToFactor())
        && Objects.equals(stored.getCashAmount(), request.getCashAmount())
        && Objects.equals(stored.getFractionPrice(), request.getFractionPrice());
  }

  /**
   * The saved successor of a request: chosen by id, or the proposal, saved now unless the instrument exists already.
   *
   * @return the successor, null for a merger in cash only
   */
  private Security resolveSuccessor(Security old, SecurityAction request, Security proposal) throws Exception {
    Integer successorId = idOf(request.getSecurityNew());
    Security successor = successorId == null ? null
        : securities.findById(successorId).orElseThrow(MergerActionService::successorNotFound);
    if (successor == null && proposal != null) {
      successor = proposal.getIdSecuritycurrency() != null ? proposal
          : securities.findByIsinAndCurrency(proposal.getIsin(), proposal.getCurrency());
      if (successor == null) {
        successor = securities.saveOnlyAttributes(proposal, null, Set.of());
      }
    }
    if (successor == null && StringUtils.hasText(request.getIsinNew())) {
      throw successorNotFound();
    }
    if (successor != null && Objects.equals(successor.getIdSecuritycurrency(), old.getIdSecuritycurrency())) {
      throw new DataViolationException("isin.new", "gt.security.action.merger.same.security", null);
    }
    return successor;
  }

  /** Applies the rules of the cash amount, the ratio, the fraction price and the note. */
  static void validateTerms(SecurityAction request, Security successor) {
    Double cash = request.getCashAmount();
    if (successor == null && cash == null) {
      throw new DataViolationException("cash.amount", "gt.security.action.merger.empty", null);
    }
    if (cash != null && !(cash > 0 && Double.isFinite(cash))) {
      throw new DataViolationException("cash.amount", "gt.security.action.merger.cash.invalid", null);
    }
    if (successor == null) {
      if (request.getFromFactor() != null || request.getToFactor() != null || request.getFractionPrice() != null
          || request.getMergerTaxTreatmentDe() != null) {
        throw new DataViolationException("cash.amount", "gt.security.action.merger.cash.only.fields", null);
      }
    } else if (request.getFromFactor() == null || request.getToFactor() == null || request.getFromFactor() <= 0
        || request.getToFactor() <= 0) {
      throw new DataViolationException("from.factor", "gt.security.action.merger.ratio.invalid", null);
    }
    Double fractionPrice = request.getFractionPrice();
    if (fractionPrice != null && !(fractionPrice > 0 && Double.isFinite(fractionPrice))) {
      throw new DataViolationException("fraction.price", "gt.security.action.fraction.price.invalid", null);
    }
    validateNote(request.getNote());
  }

  /** Copies the terms of a validated request onto the stored merger. */
  private static void copyTerms(SecurityAction request, Security successor, SecurityAction stored) {
    stored.setActionDate(request.getActionDate());
    stored.setSecurityNew(successor);
    stored.setIsinNew(successor == null ? null : successor.getIsin());
    stored.setFromFactor(successor == null ? null : request.getFromFactor());
    stored.setToFactor(successor == null ? null : request.getToFactor());
    stored.setCashAmount(request.getCashAmount());
    stored.setFractionPrice(request.getFractionPrice());
    stored.setMergerTaxTreatmentDe(successor == null ? null : treatment(request.getMergerTaxTreatmentDe()));
    stored.setNote(request.getNote());
  }

  private static MergerTaxTreatmentDe treatment(MergerTaxTreatmentDe requested) {
    return requested == null ? MergerTaxTreatmentDe.UNDETERMINED : requested;
  }

  private void notifyTenants(SecurityAction action, Integer adminId, Set<Integer> tenants) {
    String subject = "Merger: " + action.getIsinOld() + " -> "
        + (action.getIsinNew() == null ? "cash" : action.getIsinNew());
    StringBuilder body = new StringBuilder("Merger on %s.".formatted(action.getActionDate()));
    if (action.getCashAmount() != null) {
      body.append(
          " Cash per old unit: %s %s.".formatted(action.getCashAmount(), action.getSecurityOld().getCurrency()));
    }
    if (action.getIsinNew() != null) {
      body.append(" Old units : successor units = %d : %d.".formatted(action.getFromFactor(), action.getToFactor()));
    }
    for (Integer tenant : tenants) {
      try {
        users.findByIdTenant(tenant)
            .ifPresent(user -> mail.sendInternalMail(adminId, user.getIdUser(), subject, body.toString()));
      } catch (RuntimeException e) {
        LOG.warn("Could not send merger notification to tenant {}", tenant, e);
      }
    }
  }

  private static void validateNote(String note) {
    if (note != null && note.length() > MAX_NOTE_LENGTH) {
      throw new DataViolationException("note", "gt.security.action.merger.note.too.long", null);
    }
  }

  private static void requireActionDate(LocalDate date) {
    if (date == null) {
      throw new DataViolationException("action.date", "gt.security.action.merger.date.required", null);
    }
  }

  private static Integer idOf(Security security) {
    return security == null ? null : security.getIdSecuritycurrency();
  }

  private static DataViolationException successorNotFound() {
    return new DataViolationException("isin.new", "gt.security.action.merger.successor.not.found", null);
  }

  private static DataViolationException immutable() {
    return new DataViolationException("action.type", "gt.security.action.immutable", null);
  }
}
