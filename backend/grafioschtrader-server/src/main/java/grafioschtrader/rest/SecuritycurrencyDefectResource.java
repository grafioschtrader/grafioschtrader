package grafioschtrader.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import grafiosch.entities.User;
import grafiosch.error.ErrorWrapper;
import grafiosch.error.SingleNativeMsgError;
import grafioschtrader.defect.ConnectorProposalService;
import grafioschtrader.defect.ConnectorProposals;
import grafioschtrader.defect.DefectResearchDetail;
import grafioschtrader.defect.DefectResearchService;
import grafioschtrader.defect.DefectResearchViewService;
import grafioschtrader.defect.DefectSuggestion;
import grafioschtrader.defect.DefectSuggestionService;
import grafioschtrader.defect.InstrumentDefectGroup;
import grafioschtrader.defect.InstrumentDefectList;
import grafioschtrader.defect.InstrumentDeletionCheck;
import grafioschtrader.defect.InstrumentDeletionService;
import grafioschtrader.defect.SecuritycurrencyDefectService;
import grafioschtrader.defect.TradingVenueList;
import grafioschtrader.defect.TradingVenueService;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchOffer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * REST controller of the instrument defects: securities and currency pairs whose connector or product link no longer
 * works and that a user has to repair in the normal edit dialog.
 *
 * <p>
 * Every endpoint that names an instrument first checks that the caller may see it: a private security of another tenant
 * is refused even for an administrator. The defects themselves are repaired by saving the instrument; this controller
 * only reads them, dismisses a stored one and has their cause researched for an administrator.
 * </p>
 */
@RestController
@RequestMapping(RequestGTMappings.SECURITYCURRENCYDEFECT_MAP)
@Tag(name = RequestGTMappings.SECURITYCURRENCYDEFECT, description = "Controller for instrument defects")
public class SecuritycurrencyDefectResource {

  private static final String ID_DESCRIPTION = "Identifier of the security or currency pair";
  private static final String FIELD_DESCRIPTION = "Column name of the defective field, e.g. id_connector_history";

  @Autowired
  private SecuritycurrencyDefectService securitycurrencyDefectService;

  @Autowired
  private DefectSuggestionService defectSuggestionService;

  @Autowired
  private TradingVenueService tradingVenueService;

  @Autowired
  private InstrumentDeletionService instrumentDeletionService;

  @Autowired
  private DefectResearchService defectResearchService;

  @Autowired
  private DefectResearchViewService defectResearchViewService;

  @Autowired
  private ConnectorProposalService connectorProposalService;

  @Autowired
  private MessageSource messageSource;

  /** Answers the conflict with a running research with its own status and a translated message. */
  @ExceptionHandler(ResponseStatusException.class)
  public ResponseEntity<ErrorWrapper> conflict(ResponseStatusException ex) {
    return ResponseEntity.status(ex.getStatusCode()).body(new ErrorWrapper(
        new SingleNativeMsgError(messageSource.getMessage(ex.getReason(), null, getUser().createAndGetJavaLocale()))));
  }

  @Operation(summary = "All visible defective instruments", description = """
      Returns every defective public instrument and the defective private securities of the caller's tenant, ordered
      by name. Inactive securities and instruments without price data are left out. suggestionsAvailable tells for each
      instrument whether corrections can be requested.""", tags = { RequestGTMappings.SECURITYCURRENCYDEFECT })
  @GetMapping(produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<InstrumentDefectList> getAll() {
    InstrumentDefectList list = defectSuggestionService.getVisibleDefects(getUser());
    defectResearchService.addResearch(getUser(), list.groups);
    connectorProposalService.addSolutions(getUser(), list.groups);
    return new ResponseEntity<>(list, HttpStatus.OK);
  }

  @Operation(summary = "Defects of one instrument", description = """
      Returns the instrument with its current defects. An instrument without defects has an empty list; the tab then
      marks it as resolved.""", tags = { RequestGTMappings.SECURITYCURRENCYDEFECT })
  @GetMapping(value = "/{idSecuritycurrency}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<InstrumentDefectGroup> getByIdSecuritycurrency(
      @Parameter(description = ID_DESCRIPTION, required = true) @PathVariable final Integer idSecuritycurrency) {
    InstrumentDefectGroup group = defectSuggestionService.getDefectGroup(getUser(), idSecuritycurrency);
    defectResearchService.addResearch(getUser(), List.of(group));
    connectorProposalService.addSolutions(getUser(), List.of(group));
    return new ResponseEntity<>(group, HttpStatus.OK);
  }

  @Operation(summary = "Corrections for the defects of a security", description = """
      Suggests to an administrator the end of a security that a recorded security action has replaced and that nobody
      needs any more; no other instance is asked then. Otherwise asks the other GTNet instances that offer security
      metadata how they load this public security and returns the corrections this instance could save. Empty for a
      currency pair, a private security, a security without currency or without both ISIN and ticker, and when no other
      instance can be asked.""", tags = { RequestGTMappings.SECURITYCURRENCYDEFECT })
  @GetMapping(value = "/{idSecuritycurrency}/suggestions", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<DefectSuggestion>> getSuggestions(
      @Parameter(description = ID_DESCRIPTION, required = true) @PathVariable final Integer idSecuritycurrency) {
    return new ResponseEntity<>(defectSuggestionService.getSuggestions(getUser(), idSecuritycurrency), HttpStatus.OK);
  }

  @Operation(summary = "Trading venues of a defective security", description = """
      Asks Consorsbank and onvista at which venues the security is quoted in its currency and of which day the last
      price is. Refused for anything but a public security with a valid ISIN.""", tags = {
      RequestGTMappings.SECURITYCURRENCYDEFECT })
  @GetMapping(value = "/{idSecuritycurrency}/venues", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<TradingVenueList> getTradingVenues(
      @Parameter(description = ID_DESCRIPTION, required = true) @PathVariable final Integer idSecuritycurrency) {
    return new ResponseEntity<>(tradingVenueService.getVenues(getUser(), idSecuritycurrency), HttpStatus.OK);
  }

  @Operation(summary = "Replacements for all defective connectors", description = """
      Returns every currency pair and every public security with a valid ISIN whose history, intraday or dividend
      connector is defective, one row per connector, with the connectors the last search found. An administrator also
      gets the securities that can end, because a security action has replaced them or other GTNet instances have ended
      them. Taking a proposal over is a normal save of the instrument.""", tags = { RequestGTMappings.SECURITYCURRENCYDEFECT })
  @GetMapping(value = "/connectors", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<ConnectorProposals> getConnectorProposals() {
    return new ResponseEntity<>(connectorProposalService.getProposals(getUser()), HttpStatus.OK);
  }

  @Operation(summary = "Admin starts the search for replacements in the background", description = """
      Answers 202 as well when a search is waiting or running already.""", tags = {
      RequestGTMappings.SECURITYCURRENCYDEFECT })
  @PreAuthorize("hasRole('ADMIN')")
  @PostMapping(value = "/connectors")
  public ResponseEntity<Void> startConnectorSearch() {
    connectorProposalService.start();
    return ResponseEntity.accepted().build();
  }

  @Operation(summary = "Dismiss a stored defect", description = """
      Deletes a stored defect of the instrument, for example a false alarm of the missing dividend connector. Requires
      the right to edit the instrument. Computed defects cannot be dismissed. Answers 204 also when the row is already
      gone.""", tags = { RequestGTMappings.SECURITYCURRENCYDEFECT })
  @DeleteMapping(value = "/{idSecuritycurrency}/{field}")
  public ResponseEntity<Void> dismiss(
      @Parameter(description = ID_DESCRIPTION, required = true) @PathVariable final Integer idSecuritycurrency,
      @Parameter(description = FIELD_DESCRIPTION, required = true) @PathVariable final String field) {
    securitycurrencyDefectService.dismiss(getUser(), idSecuritycurrency, field);
    return ResponseEntity.noContent().build();
  }

  @Operation(summary = "Whether a defective security can be deleted", description = """
      Tells whether the caller may delete the security, which requires the right to edit it and that nothing but
      watchlists refers to it, and from how many watchlists, of all tenants and of other tenants, the deletion would
      remove it. A currency pair is never deletable here.""", tags = { RequestGTMappings.SECURITYCURRENCYDEFECT })
  @GetMapping(value = "/{idSecuritycurrency}/deletion", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<InstrumentDeletionCheck> getDeletionCheck(
      @Parameter(description = ID_DESCRIPTION, required = true) @PathVariable final Integer idSecuritycurrency) {
    return new ResponseEntity<>(instrumentDeletionService.check(getUser(), idSecuritycurrency), HttpStatus.OK);
  }

  @Operation(summary = "Delete a defective security", description = """
      Removes the security from the watchlists of every tenant and deletes it with its prices, dividends and splits.
      Refused when the caller may not edit it or when anything but watchlists refers to it.""", tags = {
      RequestGTMappings.SECURITYCURRENCYDEFECT })
  @DeleteMapping(value = "/{idSecuritycurrency}")
  public ResponseEntity<Void> deleteInstrument(
      @Parameter(description = ID_DESCRIPTION, required = true) @PathVariable final Integer idSecuritycurrency) {
    instrumentDeletionService.delete(getUser(), idSecuritycurrency);
    return ResponseEntity.noContent().build();
  }

  @Operation(summary = "Admin reads what a research of a cause with a language model costs and passes on", tags = {
      RequestGTMappings.SECURITYCURRENCYDEFECT })
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping(value = "/research", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<ResearchOffer> getResearchOffer() {
    return new ResponseEntity<>(defectResearchService.offer(getUser()), HttpStatus.OK);
  }

  @Operation(summary = "Admin starts the research of the cause in the background", description = """
      Answers 202 as well when a research of the security is waiting or running already. Refused for an instrument that
      is not researchable.""", tags = { RequestGTMappings.SECURITYCURRENCYDEFECT })
  @PreAuthorize("hasRole('ADMIN')")
  @PostMapping(value = "/{idSecuritycurrency}/research")
  public ResponseEntity<Void> startResearch(
      @Parameter(description = ID_DESCRIPTION, required = true) @PathVariable final Integer idSecuritycurrency) {
    defectResearchService.start(idSecuritycurrency, getUser());
    return ResponseEntity.accepted().build();
  }

  @Operation(summary = "Admin reads the result of the researches", description = """
      Returns the latest finding and a later research that settled nothing, with the quotations of the sources and the
      dialog in which each event can be taken over. Answers 204 without a result.""", tags = {
      RequestGTMappings.SECURITYCURRENCYDEFECT })
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping(value = "/{idSecuritycurrency}/research", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<DefectResearchDetail> getResearch(
      @Parameter(description = ID_DESCRIPTION, required = true) @PathVariable final Integer idSecuritycurrency) {
    return defectResearchViewService.detail(idSecuritycurrency, getUser()).map(ResponseEntity::ok)
        .orElseGet(() -> ResponseEntity.noContent().build());
  }

  @Operation(summary = "Admin discards the result of the researches", description = """
      Deletes the result. Steps of security actions that went into a hint stay there, and so does every defect. Answers
      409 while a research is waiting or running.""", tags = { RequestGTMappings.SECURITYCURRENCYDEFECT })
  @PreAuthorize("hasRole('ADMIN')")
  @DeleteMapping(value = "/{idSecuritycurrency}/research")
  public ResponseEntity<Void> discardResearch(
      @Parameter(description = ID_DESCRIPTION, required = true) @PathVariable final Integer idSecuritycurrency) {
    defectResearchService.discard(idSecuritycurrency, getUser());
    return ResponseEntity.noContent().build();
  }

  private static User getUser() {
    return (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
  }
}
