package grafioschtrader.rest;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.entities.User;
import grafiosch.error.ErrorWrapper;
import grafiosch.error.SingleNativeMsgError;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.dto.MergerApplyRequestDto;
import grafioschtrader.dto.MergerPreviewDto;
import grafioschtrader.dto.SecurityActionHintDtos.HintDecision;
import grafioschtrader.dto.SecurityActionHintDtos.HintDetail;
import grafioschtrader.dto.SecurityActionHintDtos.HintList;
import grafioschtrader.dto.SecurityActionHintDtos.RecordRequest;
import grafioschtrader.dto.SecurityActionHintDtos.RecordStart;
import grafioschtrader.dto.SecurityActionHintDtos.RecordableHint;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchOffer;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchRequest;
import grafioschtrader.dto.SecurityActionTreeData;
import grafioschtrader.dto.SpinOffAllocationProposalDto;
import grafioschtrader.dto.SpinOffAllocationRequestDto;
import grafioschtrader.dto.SpinOffApplyRequestDto;
import grafioschtrader.dto.SpinOffPreviewDto;
import grafioschtrader.dto.SpinOffProviderSplitsDto;
import grafioschtrader.dto.SpinOffWithholdingDto;
import grafioschtrader.dto.SpinOffWithholdingRowDto;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.SecurityTransfer;
import grafioschtrader.gtnet.SecurityActionPeerService;
import grafioschtrader.instrument.SpinOffHistoryBasisService;
import grafioschtrader.securityaction.research.SecurityActionResearchService;
import grafioschtrader.service.MergerActionService;
import grafioschtrader.service.SecurityActionHintRecordingService;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.service.SecurityActionHintService.CaseReference;
import grafioschtrader.service.SecurityActionHintViewService;
import grafioschtrader.service.SecurityActionService;
import grafioschtrader.service.SpinOffActionService;
import grafioschtrader.types.MergerTaxTreatmentDe;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpinOffHistoryBasis;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

/**
 * REST controller for system security actions and user account transfers.
 */
@RestController
@RequestMapping("/api/securityaction")
@Tag(name = "SecurityAction", description = "System security actions and security account transfers")
public class SecurityActionResource {

  /** Option key of the automatically decided history basis of a spin-off. */
  private static final String HISTORY_BASIS_AUTOMATIC = "AUTOMATIC";

  @Autowired
  private SecurityActionService securityActionService;

  @Autowired
  private SpinOffActionService spinOffActionService;

  @Autowired
  private SpinOffHistoryBasisService spinOffHistoryBasisService;

  @Autowired
  private MergerActionService mergerActionService;

  @Autowired
  private SecurityActionHintService securityActionHintService;

  @Autowired
  private SecurityActionHintViewService securityActionHintViewService;

  @Autowired
  private SecurityActionHintRecordingService securityActionHintRecordingService;

  @Autowired
  private SecurityActionPeerService securityActionPeerService;

  @Autowired
  private SecurityActionResearchService securityActionResearchService;

  @Autowired
  private MessageSource messageSource;

  /** Answers the conflict of a case that has changed with its own status and a translated message. */
  @ExceptionHandler(ResponseStatusException.class)
  public ResponseEntity<ErrorWrapper> conflict(ResponseStatusException ex) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return ResponseEntity.status(ex.getStatusCode()).body(new ErrorWrapper(
        new SingleNativeMsgError(messageSource.getMessage(ex.getReason(), null, user.createAndGetJavaLocale()))));
  }

  @Operation(summary = "Returns tree data for the SecurityAction TreeTable")
  @GetMapping("/tree")
  public ResponseEntity<SecurityActionTreeData> getTree() {
    return ResponseEntity.ok(securityActionService.getTreeData());
  }

  /**
   * Creates a system action. Instrument lookup can take several seconds, so it runs before the save transaction. The
   * targets of a spin-off are first checked for duplicates and for the parent, so that no lookup runs needlessly. A
   * merger looks up its successor the same way.
   *
   * @param hintId       the case of a missing action this recording settles, null without one
   * @param hintRevision the revision the form was opened with; the request is refused with 409 when it is outdated
   * @param hintStep     key of the step taken over, null when the case is completed by hand
   */
  @Operation(summary = "Admin creates an ISIN change, spin-off or merger")
  @PreAuthorize("hasRole('ADMIN')")
  @PostMapping
  public ResponseEntity<SecurityAction> createSecurityAction(@RequestBody SecurityAction securityAction,
      @RequestParam(required = false) Integer hintId, @RequestParam(required = false) Integer hintRevision,
      @RequestParam(required = false) String hintStep) throws Exception {
    CaseReference reference = hintId == null ? null : new CaseReference(hintId, hintRevision, hintStep);
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (securityAction.getActionType() == SecurityActionType.SPIN_OFF) {
      spinOffActionService.requireDistinctTargets(securityAction);
      Map<Integer, Security> targets = lookUpTargets(securityAction, user.createAndGetJavaLocale());
      return ResponseEntity.ok(record(reference, idOfOldSecurity(securityAction),
          () -> spinOffActionService.record(securityAction, targets, user)));
    }
    if (securityAction.getActionType() == SecurityActionType.MERGER) {
      var successor = mergerActionService.lookUpSuccessor(securityAction, user.createAndGetJavaLocale());
      return ResponseEntity.ok(record(reference, idOfOldSecurity(securityAction),
          () -> mergerActionService.record(securityAction, successor, user)));
    }
    return ResponseEntity.ok(securityActionHintRecordingService.recordIsinChange(securityAction, reference, user));
  }

  private SecurityAction record(CaseReference reference, Integer idSecurityOld, Callable<SecurityAction> recording)
      throws Exception {
    return reference == null ? recording.call()
        : securityActionHintService.recordFromCase(reference, idSecurityOld, recording);
  }

  private static Integer idOfOldSecurity(SecurityAction action) {
    return action.getSecurityOld() == null ? null : action.getSecurityOld().getIdSecuritycurrency();
  }

  @Operation(summary = "Admin reads the cases of missing security actions, the latest reported first")
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping("/hints")
  public HintList getHints(
      @Parameter(description = "Wanted states, without one the cases that need a decision") @RequestParam(required = false) List<SecurityActionHintState> states,
      @RequestParam(required = false) Integer idSecuritycurrency, @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "100") int size) {
    return securityActionHintViewService.list(states, idSecuritycurrency, page, size);
  }

  @Operation(summary = "Admin reads a case with its steps and the values of the next form")
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping("/hints/{id}")
  public HintDetail getHint(@PathVariable Integer id) {
    return securityActionHintViewService.detail(id);
  }

  @Operation(summary = "Admin reads the ISIN changes that can be recorded without a form")
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping("/hints/recordable")
  public List<RecordableHint> getRecordableHints() {
    return securityActionHintViewService.recordable();
  }

  /** Answers 202: every case is recorded by a background task of its own, whose state the list of the cases tells. */
  @Operation(summary = "Admin records the ISIN changes of several cases in the background")
  @PreAuthorize("hasRole('ADMIN')")
  @PostMapping("/hints/record")
  public ResponseEntity<RecordStart> recordHints(
      @RequestBody @NotEmpty @Size(max = 500) List<@Valid RecordRequest> requests) {
    return ResponseEntity.accepted().body(securityActionHintRecordingService.start(requests, currentUser()));
  }

  /** Runs without a transaction of its own, because the answers of the peers can take a minute. */
  @Operation(summary = "Admin asks the GTNet peers about a case")
  @PreAuthorize("hasRole('ADMIN')")
  @PostMapping("/hints/{id}/peers")
  public HintDetail askPeers(@PathVariable Integer id) {
    if (!securityActionPeerService.hasSuppliers()) {
      throw new DataViolationException("gtnet", "gt.security.action.hint.no.peer", null);
    }
    securityActionHintViewService.detail(id);
    securityActionPeerService.checkCase(id);
    return securityActionHintViewService.detail(id);
  }

  @Operation(summary = "Admin dismisses or reopens a case")
  @PreAuthorize("hasRole('ADMIN')")
  @PostMapping("/hints/{id}/decision")
  public HintDetail decideHint(@PathVariable Integer id, @Valid @RequestBody HintDecision decision) {
    securityActionHintService.decide(id, decision.revision(), decision.reason());
    return securityActionHintViewService.detail(id);
  }

  @Operation(summary = "Admin reads what a research with a language model costs and passes on")
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping("/hints/research")
  public ResearchOffer getResearchOffer() {
    return securityActionResearchService.offer(currentUser());
  }

  /** Answers 202 as well when a research of the case is waiting or running already. */
  @Operation(summary = "Admin starts the research of a case in the background")
  @PreAuthorize("hasRole('ADMIN')")
  @PostMapping("/hints/{id}/research")
  public ResponseEntity<Void> startResearch(@PathVariable Integer id, @Valid @RequestBody ResearchRequest request) {
    securityActionResearchService.start(id, request.revision(), currentUser());
    return ResponseEntity.accepted().build();
  }

  @Operation(summary = "Admin discards the outcome of a research with the steps that rest on it alone")
  @PreAuthorize("hasRole('ADMIN')")
  @DeleteMapping("/hints/{id}/research")
  public HintDetail discardResearch(@PathVariable Integer id, @RequestParam Integer revision) {
    securityActionHintService.discardResearch(id, revision);
    return securityActionHintViewService.detail(id);
  }

  private static User currentUser() {
    return (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
  }

  /**
   * Looks up every target of a spin-off that has no saved instrument yet, by its ISIN and trading currency.
   *
   * @return the proposed instrument of each such allotment, keyed by the index of the allotment
   */
  private Map<Integer, Security> lookUpTargets(SecurityAction action, Locale locale) {
    Security parent = action.getSecurityOld();
    Map<Integer, Security> proposals = new HashMap<>();
    List<SecurityActionAllotment> allotments = action.getAllotments();
    for (int i = 0; i < allotments.size(); i++) {
      SecurityActionAllotment allotment = allotments.get(i);
      Security child = allotment.getSecurityNew();
      if (child == null || child.getIdSecuritycurrency() == null) {
        proposals.put(i, spinOffActionService.previewChild(parent == null ? null : parent.getIdSecuritycurrency(),
            allotment.getIsinNew(), child == null ? null : child.getCurrency(), action.getActionDate(), locale));
      }
    }
    return proposals;
  }

  @Operation(summary = "Returns the system security action types")
  @GetMapping("/actiontypes")
  public List<ValueKeyHtmlSelectOptions> getActionTypes() {
    return enumOptions(SecurityActionType.values());
  }

  @Operation(summary = "Returns the German tax treatment options for spin-offs")
  @GetMapping("/spinoff/taxtreatments")
  public List<ValueKeyHtmlSelectOptions> getSpinOffTaxTreatments() {
    return enumOptions(SpinOffTaxTreatmentDe.values());
  }

  @GetMapping("/spinoff/decisions")
  public List<ValueKeyHtmlSelectOptions> getSpinOffDecisions() {
    return enumOptions(SpinOffPreviewDto.Decision.values());
  }

  @Operation(summary = "Returns the German tax treatment options for mergers with a successor")
  @GetMapping("/merger/taxtreatments")
  public List<ValueKeyHtmlSelectOptions> getMergerTaxTreatments() {
    return enumOptions(MergerTaxTreatmentDe.values());
  }

  @Operation(summary = "Returns the decision options of a securities account in the merger preview")
  @GetMapping("/merger/decisions")
  public List<ValueKeyHtmlSelectOptions> getMergerDecisions() {
    return enumOptions(MergerPreviewDto.Decision.values());
  }

  @Operation(summary = "Admin previews an existing or proposed spin-off child instrument")
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping("/spinoff/child")
  public Security previewSpinOffChild(@RequestParam Integer idSecurityOld, @RequestParam String isin,
      @RequestParam String currency,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate actionDate) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return spinOffActionService.previewChild(idSecurityOld, isin, currency, actionDate, user.createAndGetJavaLocale());
  }

  @Operation(summary = "Admin proposes the allocation of every spin-off target from historical prices")
  @PreAuthorize("hasRole('ADMIN')")
  @PostMapping("/spinoff/allocation")
  public SpinOffAllocationProposalDto proposeSpinOffAllocation(@RequestBody SpinOffAllocationRequestDto request) {
    return spinOffActionService.proposeAllocation(request);
  }

  @Operation(summary = "Admin reads the provider splits and the history basis of a spin-off parent around a date")
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping("/spinoff/providersplits")
  public SpinOffProviderSplitsDto getSpinOffProviderSplits(@RequestParam Integer idSecurityOld,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate actionDate) {
    return spinOffHistoryBasisService.describe(idSecurityOld, actionDate);
  }

  /**
   * Options of the history basis setting of a spin-off: automatic returns the decision to the parent refresh, the two
   * others set it. Undetermined is a result of the automatic decision and no setting of its own.
   */
  @Operation(summary = "Returns the history basis options an administrator can set for a spin-off")
  @GetMapping("/spinoff/historybases")
  public List<ValueKeyHtmlSelectOptions> getSpinOffHistoryBases() {
    return List.of(new ValueKeyHtmlSelectOptions(HISTORY_BASIS_AUTOMATIC, HISTORY_BASIS_AUTOMATIC),
        new ValueKeyHtmlSelectOptions(SpinOffHistoryBasis.UNADJUSTED.name(), SpinOffHistoryBasis.UNADJUSTED.name()),
        new ValueKeyHtmlSelectOptions(SpinOffHistoryBasis.ADJUSTED.name(), SpinOffHistoryBasis.ADJUSTED.name()));
  }

  /**
   * Corrects a spin-off or a merger. Without an active application targets may be added to a spin-off and every term of
   * a merger may change; a new target or successor without a saved instrument is looked up before the correction
   * transaction, like on recording.
   */
  @Operation(summary = "Admin corrects a spin-off or a merger")
  @PreAuthorize("hasRole('ADMIN')")
  @PutMapping("/{id}")
  public SecurityAction correctSpinOff(@PathVariable Integer id, @RequestBody SecurityAction action) throws Exception {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (action.getActionType() == SecurityActionType.MERGER) {
      return mergerActionService.correct(id, action,
          mergerActionService.lookUpSuccessor(action, user.createAndGetJavaLocale()));
    }
    spinOffActionService.requireDistinctTargets(action);
    return spinOffActionService.correct(id, action, lookUpTargets(action, user.createAndGetJavaLocale()));
  }

  private List<ValueKeyHtmlSelectOptions> enumOptions(Enum<?>[] values) {
    return Arrays.stream(values).map(option -> new ValueKeyHtmlSelectOptions(option.name(), option.name())).toList();
  }

  /**
   * Deletes an ISIN change event. Restricted to an administrator, because the event is shared data that only an
   * administrator creates; the absence of applications is a precondition, not an ownership check.
   */
  @Operation(summary = "Admin deletes a system action (only if no applications exist)")
  @PreAuthorize("hasRole('ADMIN')")
  @DeleteMapping("/{id}")
  public ResponseEntity<Void> deleteSecurityAction(@PathVariable Integer id) {
    securityActionService.deleteSecurityAction(id);
    return ResponseEntity.noContent().build();
  }

  @Operation(summary = "Previews spin-off bookings for the current tenant")
  @GetMapping("/{id}/spinoff/preview")
  public SpinOffPreviewDto previewSpinOff(@PathVariable Integer id) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return securityActionService.previewSpinOff(id, user.getIdTenant());
  }

  /**
   * Applies a security action. An ISIN change needs no body; a spin-off needs the plan version of the confirmed preview
   * and one decision per securities account.
   */
  @Operation(summary = "User applies a security action to their holdings")
  @PostMapping("/{id}/apply")
  public ResponseEntity<SecurityActionApplication> applySecurityAction(@PathVariable Integer id,
      @RequestBody(required = false) SpinOffApplyRequestDto request) {
    return ResponseEntity.ok(securityActionService.applySecurityAction(id, request));
  }

  @Operation(summary = "Previews merger bookings for the current tenant")
  @GetMapping("/{id}/merger/preview")
  public MergerPreviewDto previewMerger(@PathVariable Integer id) {
    return securityActionService.previewMerger(id);
  }

  /**
   * Applies a merger with the plan version of the confirmed preview and one decision per securities account: book the
   * bookings, connect the own bookings of the user, or skip the account.
   */
  @Operation(summary = "User applies a merger to their holdings")
  @PostMapping("/{id}/merger/apply")
  public ResponseEntity<SecurityActionApplication> applyMerger(@PathVariable Integer id,
      @RequestBody MergerApplyRequestDto request) {
    return ResponseEntity.ok(securityActionService.applyMerger(id, request));
  }

  @Operation(summary = "Returns the child bookings of the tenant's applied spin-off with their withheld tax")
  @GetMapping("/{id}/spinoff/withholding")
  public List<SpinOffWithholdingRowDto> getSpinOffWithholding(@PathVariable Integer id) {
    return securityActionService.getSpinOffWithholding(id);
  }

  /**
   * Corrects the tax a bank withheld on child bookings of the tenant's active application of a spin-off, for example
   * after a refund. A positive amount requires the target to be taxed as a distribution.
   */
  @Operation(summary = "User corrects the withheld tax of child bookings of an applied spin-off")
  @PutMapping("/{id}/spinoff/withholding")
  public ResponseEntity<Void> correctSpinOffWithholding(@PathVariable Integer id,
      @RequestBody List<SpinOffWithholdingDto> withholdings) {
    securityActionService.correctSpinOffWithholding(id, withholdings);
    return ResponseEntity.noContent().build();
  }

  public ResponseEntity<SecurityActionApplication> applySecurityAction(Integer id) {
    return applySecurityAction(id, null);
  }

  @Operation(summary = "User reverses an applied ISIN change, spin-off or merger")
  @PostMapping("/{id}/reverse")
  public ResponseEntity<Void> reverseSecurityAction(@PathVariable Integer id) {
    securityActionService.reverseSecurityAction(id);
    return ResponseEntity.noContent().build();
  }

  @Operation(summary = "User creates a security transfer between accounts")
  @PostMapping("/transfer")
  public ResponseEntity<SecurityTransfer> createTransfer(@RequestBody SecurityTransfer securityTransfer) {
    return ResponseEntity.ok(securityActionService.createTransfer(securityTransfer));
  }

  @Operation(summary = "User reverses/deletes a security transfer")
  @DeleteMapping("/transfer/{id}")
  public ResponseEntity<Void> reverseTransfer(@PathVariable Integer id) {
    securityActionService.reverseTransfer(id);
    return ResponseEntity.noContent().build();
  }
}
