package grafioschtrader.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import grafiosch.common.ClientClock;
import grafiosch.entities.User;
import grafioschtrader.dto.ActiveToExtension;
import grafioschtrader.dto.ActiveToExtensionRequest;
import grafioschtrader.dto.ActiveToExtensionResult;
import grafioschtrader.dto.OutsideActiveRangeDetail;
import grafioschtrader.dto.OutsideActiveRangeNotice;
import grafioschtrader.dto.OutsideActiveRangeNoticeRequest;
import grafioschtrader.dto.OutsideActiveRangeNoticeResult;
import grafioschtrader.dto.SecurityOutsideActiveRange;
import grafioschtrader.service.SecurityActiveToExtensionService;
import grafioschtrader.service.SecurityOutsideActiveRangeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

/**
 * Administrator view of the securities that main tenants traded outside their active range or still hold after its
 * end. Such a transaction or holding removes days from the period performance report without the calendar of missing
 * prices showing them. The administrator corrects the shared security or asks the affected clients, with a notice of
 * fixed text, to correct a transaction date or book a redemption.
 */
@RestController
@RequestMapping(RequestGTMappings.SECURITY_OUTSIDE_ACTIVE_RANGE_MAP)
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = RequestGTMappings.SECURITY_OUTSIDE_ACTIVE_RANGE, description = """
    Securities traded or held outside their active range, the transactions and open positions of the clients
    concerned, and the notice to these clients. Only for administrators.""")
public class SecurityOutsideActiveRangeResource {

  private final SecurityOutsideActiveRangeService securityOutsideActiveRangeService;
  private final SecurityActiveToExtensionService securityActiveToExtensionService;

  public SecurityOutsideActiveRangeResource(SecurityOutsideActiveRangeService securityOutsideActiveRangeService,
      SecurityActiveToExtensionService securityActiveToExtensionService) {
    this.securityOutsideActiveRangeService = securityOutsideActiveRangeService;
    this.securityActiveToExtensionService = securityActiveToExtensionService;
  }

  @Operation(summary = "Returns every security traded or still held outside its active range", description = """
      Considers the transactions and open holdings of main clients only. Ordered by security name. Only for
      administrators.""", tags = { RequestGTMappings.SECURITY_OUTSIDE_ACTIVE_RANGE })
  @GetMapping(produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<SecurityOutsideActiveRange>> getSecurities() {
    return ResponseEntity.ok(securityOutsideActiveRangeService.getSecurities(ClientClock.today()));
  }

  @Operation(summary = "Returns the transactions outside the active range and the open positions after the end of one security", description = """
      One row per transaction and per open position, with client, users with write access, portfolio and securities
      account. Only for administrators.""", tags = { RequestGTMappings.SECURITY_OUTSIDE_ACTIVE_RANGE })
  @GetMapping(value = "/{idSecuritycurrency}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<OutsideActiveRangeDetail>> getDetails(@PathVariable final Integer idSecuritycurrency) {
    return ResponseEntity.ok(securityOutsideActiveRangeService.getDetails(idSecuritycurrency, ClientClock.today()));
  }

  @Operation(summary = "Returns the notice one client would receive", description = """
      Subject and text as the first user of the client with write access would receive them, without the note of the
      administrator, plus the nicknames of all recipients. Rejected when the client is not affected. Only for
      administrators.""", tags = { RequestGTMappings.SECURITY_OUTSIDE_ACTIVE_RANGE })
  @GetMapping(value = "/{idSecuritycurrency}/notice/{idTenant}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<OutsideActiveRangeNotice> getNotice(@PathVariable final Integer idSecuritycurrency,
      @PathVariable final Integer idTenant) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return ResponseEntity
        .ok(securityOutsideActiveRangeService.getNotice(idSecuritycurrency, idTenant, ClientClock.today(), user));
  }

  @Operation(summary = "Sends the notice to the users with write access of the given clients", description = """
      Each recipient receives the fixed text in their own language with the optional note of the administrator,
      according to their forwarding settings for personal administrator messages. Rejected before any message goes out
      when a requested client is no longer affected. Only for administrators.""", tags = {
      RequestGTMappings.SECURITY_OUTSIDE_ACTIVE_RANGE })
  @PostMapping(value = "/{idSecuritycurrency}/notice", consumes = APPLICATION_JSON_VALUE, produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<OutsideActiveRangeNoticeResult> sendNotices(@PathVariable final Integer idSecuritycurrency,
      @Valid @RequestBody final OutsideActiveRangeNoticeRequest request) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return ResponseEntity.ok(securityOutsideActiveRangeService.sendNotices(idSecuritycurrency, request,
        ClientClock.today(), user.getIdUser()));
  }

  @Operation(summary = "Proposes how to extend the active until date to the transactions after the end", description = """
      The proposed date is that of the latest transaction after the end; the proposed close is the price of the latest
      sale after the end, without one 100 for a bond and otherwise the last close. Rejected when the security has no
      transaction after its end, has no market value or is a derived instrument. Only for administrators.""", tags = {
      RequestGTMappings.SECURITY_OUTSIDE_ACTIVE_RANGE })
  @GetMapping(value = "/{idSecuritycurrency}/activetoextension", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<ActiveToExtension> getActiveToExtension(@PathVariable final Integer idSecuritycurrency) {
    return ResponseEntity.ok(securityActiveToExtensionService.getProposal(idSecuritycurrency, ClientClock.today()));
  }

  @Operation(summary = "Extends the active until date and adds the missing prices up to it", description = """
      Sets the active until date and adds a price with the given close for every trading day of the stock exchange
      after the last existing price and after the former end, up to the new date. Only for administrators.""", tags = {
      RequestGTMappings.SECURITY_OUTSIDE_ACTIVE_RANGE })
  @PostMapping(value = "/{idSecuritycurrency}/activetoextension", consumes = APPLICATION_JSON_VALUE, produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<ActiveToExtensionResult> extendActiveTo(@PathVariable final Integer idSecuritycurrency,
      @Valid @RequestBody final ActiveToExtensionRequest request) {
    return ResponseEntity
        .ok(securityActiveToExtensionService.extend(idSecuritycurrency, request, ClientClock.today()));
  }
}
