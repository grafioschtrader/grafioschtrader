package grafioschtrader.rest;

import java.util.List;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import grafiosch.entities.User;
import grafioschtrader.defect.DefectSuggestion;
import grafioschtrader.defect.DefectSuggestionService;
import grafioschtrader.defect.InstrumentDefectGroup;
import grafioschtrader.defect.InstrumentDefectList;
import grafioschtrader.defect.SecuritycurrencyDefectService;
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
 * only reads them and dismisses a stored one.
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

  @Operation(summary = "All visible defective instruments", description = """
      Returns every defective public instrument and the defective private securities of the caller's tenant, ordered
      by name. Inactive securities and instruments without price data are left out. gtnetSuggestionsAvailable tells
      whether other GTNet instances can suggest corrections.""", tags = {
      RequestGTMappings.SECURITYCURRENCYDEFECT })
  @GetMapping(produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<InstrumentDefectList> getAll() {
    return new ResponseEntity<>(defectSuggestionService.getVisibleDefects(getUser()), HttpStatus.OK);
  }

  @Operation(summary = "Defects of one instrument", description = """
      Returns the instrument with its current defects. An instrument without defects has an empty list; the tab then
      marks it as resolved.""", tags = { RequestGTMappings.SECURITYCURRENCYDEFECT })
  @GetMapping(value = "/{idSecuritycurrency}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<InstrumentDefectGroup> getByIdSecuritycurrency(
      @Parameter(description = ID_DESCRIPTION, required = true) @PathVariable final Integer idSecuritycurrency) {
    return new ResponseEntity<>(securitycurrencyDefectService.getDefectGroup(getUser(), idSecuritycurrency),
        HttpStatus.OK);
  }

  @Operation(summary = "GTNet corrections for the defects of a security", description = """
      Asks the other GTNet instances that offer security metadata how they load this public security and returns the
      corrections this instance could save. Empty for a currency pair, a private security, a security without
      currency or without both ISIN and ticker, and when no other instance can be asked.""", tags = {
      RequestGTMappings.SECURITYCURRENCYDEFECT })
  @GetMapping(value = "/{idSecuritycurrency}/suggestions", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<DefectSuggestion>> getSuggestions(
      @Parameter(description = ID_DESCRIPTION, required = true) @PathVariable final Integer idSecuritycurrency) {
    return new ResponseEntity<>(defectSuggestionService.getSuggestions(getUser(), idSecuritycurrency), HttpStatus.OK);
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

  private static User getUser() {
    return (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
  }
}
