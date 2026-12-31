package grafioschtrader.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.Auditable;
import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.error.ErrorWrapper;
import grafiosch.rest.UpdateCreateDeleteAuditResource;
import grafiosch.rest.UpdateCreateJpaRepository;
import grafiosch.rest.helper.RestHelper;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult;
import grafioschtrader.connector.instrument.generic.ConnectorDraftException;
import grafioschtrader.connector.instrument.generic.ConnectorOfferService;
import grafioschtrader.connector.instrument.generic.ConnectorOfferService.OfferPreview;
import grafioschtrader.connector.instrument.generic.GenericConnectorTestRequest;
import grafioschtrader.connector.instrument.generic.GenericConnectorTestResult;
import grafioschtrader.connector.instrument.generic.GenericConnectorTestService;
import grafioschtrader.connector.instrument.generic.GenericFeedConnectorFactory;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.gtnet.GenericConnectorPeerService;
import grafioschtrader.gtnet.GenericConnectorPeerService.PeerOffers;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Connector;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Example;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

/**
 * REST resource for managing generic feed connector definitions. Any user can create connectors (with daily limits),
 * but only admins can activate them. CRUD operations follow the Auditable ownership model.
 */
@RestController
@RequestMapping(RequestGTMappings.GENERIC_CONNECTOR_MAP)
@Tag(name = GenericConnectorDef.TABNAME, description = "CRUD for generic configurable feed connectors")
public class GenericConnectorResource extends UpdateCreateDeleteAuditResource<GenericConnectorDef> {

  @Autowired
  private GenericConnectorDefJpaRepository genericConnectorDefJpaRepository;

  @Autowired
  private GenericFeedConnectorFactory genericFeedConnectorFactory;

  @Autowired
  private GenericConnectorTestService genericConnectorTestService;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private ConnectorOfferService connectorOfferService;

  @Autowired
  private GenericConnectorPeerService genericConnectorPeerService;

  @Autowired
  private MessageSource messages;

  @Schema(description = "Offers a connector over GTNet or withdraws the offer")
  public record OfferRequest(boolean offered,
      @Schema(description = "Of the preview, needed only to offer") String fingerprint) {
  }

  @Schema(description = "An offered connector to be tried")
  public record PeerCheckRequest(Connector connector, @Schema(description = "Of one peer") List<Example> examples,
      @Schema(description = "The own connector the offer would update, null for a new one") Integer idGenericConnector) {
  }

  @Schema(description = "An offered connector to be taken over")
  public record PeerTakeOverRequest(Connector connector, String readableName,
      @Schema(description = "One text for every language of the user interface") Map<String, String> description) {
  }

  @Schema(description = "An offered connector that updates an own one")
  public record PeerUpdateRequest(Connector connector,
      @Schema(description = "Of the own connector the differences were shown for") String ownFingerprint) {
  }

  @Schema(description = "The updated connector")
  public record PeerUpdateResult(GenericConnectorDef connector, @Schema(description = """
      False when the connector is activated and saved but could not be loaded""") boolean loaded) {
  }

  @Override
  protected UpdateCreateJpaRepository<GenericConnectorDef> getUpdateCreateJpaRepository() {
    return genericConnectorDefJpaRepository;
  }

  /**
   * Prevents non-owner/non-admin users from falling through to the proposal path. The creator can edit directly
   * (checked by the base class via UserAccessHelper), but other limited users must not create change proposals for
   * connectors — they simply have no editing rights.
   */
  @Override
  protected boolean hasRightsForEditingEntity(User user, GenericConnectorDef newEntity,
      GenericConnectorDef existingEntity, Auditable parentEntity) {
    if (UserAccessHelper.hasRightsForEditingOrDeleteOnEntity(user, (Auditable) existingEntity)) {
      return true;
    }
    throw new SecurityException("No editing rights for this generic connector");
  }

  /**
   * Creates a definition and, when it is activated, reloads the generic connectors, so that it takes part in the
   * lookups and price loading without a restart.
   */
  @Override
  public ResponseEntity<GenericConnectorDef> create(@Valid @RequestBody GenericConnectorDef entity) throws Exception {
    return reloadWhenActivated(super.create(entity));
  }

  /**
   * Saves a definition and, when it is activated, reloads the generic connectors, so that a changed endpoint or URL
   * extension rule takes effect at once, for whichever dialog or client saved it.
   */
  @Override
  public ResponseEntity<GenericConnectorDef> update(@Valid @RequestBody final GenericConnectorDef entity)
      throws Exception {
    return reloadWhenActivated(super.update(entity));
  }

  private ResponseEntity<GenericConnectorDef> reloadWhenActivated(ResponseEntity<GenericConnectorDef> response) {
    if (response.getBody() != null && response.getBody().isActivated()) {
      genericFeedConnectorFactory.reload();
    }
    return response;
  }

  /**
   * Deletes a generic connector definition only if no securities or currency pairs reference it. After successful
   * deletion, reloads all generic connectors to keep the runtime registry in sync.
   */
  @Override
  public ResponseEntity<Void> deleteResource(@PathVariable final Integer id) {
    GenericConnectorDef def = genericConnectorDefJpaRepository.findById(id)
        .orElseThrow(() -> new SecurityException("Connector not found"));
    populateInstrumentCount(def);
    if (def.getInstrumentCount() > 0) {
      throw new DataViolationException("generic.connector.def", "gt.connector.def.referenced",
          new Object[] { def.getInstrumentCount() });
    }
    ResponseEntity<Void> response = super.deleteResource(id);
    genericFeedConnectorFactory.reload();
    return response;
  }

  @Operation(summary = "Return all generic connector definitions", tags = { GenericConnectorDef.TABNAME })
  @GetMapping(produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<GenericConnectorDef>> getAllGenericConnectors() {
    List<GenericConnectorDef> connectors = genericConnectorDefJpaRepository.findAll();
    connectors.forEach(this::populateInstrumentCount);
    return new ResponseEntity<>(connectors, HttpStatus.OK);
  }

  @Operation(summary = "Return a single generic connector definition by ID", tags = { GenericConnectorDef.TABNAME })
  @GetMapping(value = "/{id}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GenericConnectorDef> getGenericConnector(@PathVariable final Integer id) {
    return genericConnectorDefJpaRepository.findById(id).map(def -> {
      populateInstrumentCount(def);
      return new ResponseEntity<>(def, HttpStatus.OK);
    }).orElse(new ResponseEntity<>(HttpStatus.NOT_FOUND));
  }

  @Operation(summary = "Activate a connector (admin only). Sets activated=true.", tags = {
      GenericConnectorDef.TABNAME })
  @PostMapping(value = "/activate/{id}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GenericConnectorDef> activateConnector(@PathVariable final Integer id) {
    checkAdmin();
    return genericConnectorDefJpaRepository.findById(id).map(def -> {
      grafioschtrader.service.YamlConfigurationValidation.requireValid(
          grafioschtrader.service.YamlConfigurationValidation.Format.TOKENS, def.getTokenConfigYaml(),
          "token.config.yaml");
      def.setActivated(true);
      GenericConnectorDef saved = genericConnectorDefJpaRepository.save(def);
      genericFeedConnectorFactory.reload();
      return new ResponseEntity<>(saved, HttpStatus.OK);
    }).orElse(new ResponseEntity<>(HttpStatus.NOT_FOUND));
  }

  @Operation(summary = "Deactivate a connector (admin only). Sets activated=false.", tags = {
      GenericConnectorDef.TABNAME })
  @PostMapping(value = "/deactivate/{id}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GenericConnectorDef> deactivateConnector(@PathVariable final Integer id) {
    checkAdmin();
    return genericConnectorDefJpaRepository.findById(id).map(def -> {
      grafioschtrader.service.YamlConfigurationValidation.requireValid(
          grafioschtrader.service.YamlConfigurationValidation.Format.TOKENS, def.getTokenConfigYaml(),
          "token.config.yaml");
      def.setActivated(false);
      GenericConnectorDef saved = genericConnectorDefJpaRepository.save(def);
      genericFeedConnectorFactory.reload();
      populateInstrumentCount(saved);
      return new ResponseEntity<>(saved, HttpStatus.OK);
    }).orElse(new ResponseEntity<>(HttpStatus.NOT_FOUND));
  }

  @Operation(summary = "Reload all generic connectors from the database and re-register them as Spring beans (admin only)", tags = {
      GenericConnectorDef.TABNAME })
  @PostMapping(value = "/reload", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Void> reloadGenericConnectors() {
    checkAdmin();
    genericFeedConnectorFactory.reload();
    return ResponseEntity.ok().build();
  }

  @Operation(summary = "Test a connector endpoint with a ticker and optional date range", tags = {
      GenericConnectorDef.TABNAME })
  @PostMapping(value = "/test", consumes = APPLICATION_JSON_VALUE, produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GenericConnectorTestResult> testEndpoint(@RequestBody GenericConnectorTestRequest request) {
    return new ResponseEntity<>(genericConnectorTestService.testEndpoint(request), HttpStatus.OK);
  }

  @Operation(summary = "Show what the peers receive when this connector is offered over GTNet (admin only)", tags = {
      GenericConnectorDef.TABNAME })
  @GetMapping(value = "/{id}/gtnetoffer", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<OfferPreview> getGTNetOfferPreview(@PathVariable final Integer id) {
    checkAdmin();
    return ResponseEntity.of(connectorOfferService.preview(id));
  }

  @Operation(summary = "Offer this connector over GTNet or withdraw the offer (admin only)", tags = {
      GenericConnectorDef.TABNAME })
  @PostMapping(value = "/{id}/gtnetoffer", consumes = APPLICATION_JSON_VALUE, produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GenericConnectorDef> changeGTNetOffer(@PathVariable final Integer id,
      @RequestBody final OfferRequest request) {
    checkAdmin();
    return ResponseEntity.of(connectorOfferService.changeOffer(id, request.offered(), request.fingerprint()));
  }

  @Operation(summary = "Return the connectors the GTNet peers offer, compared with the own ones (admin only)", tags = {
      GenericConnectorDef.TABNAME })
  @GetMapping(value = "/gtnet", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<PeerOffers> getConnectorsOfPeers(@RequestParam(required = false) final String shortId) {
    checkAdmin();
    return ResponseEntity.ok(genericConnectorPeerService.findOffers(shortId));
  }

  @Operation(summary = "Try a connector of a GTNet peer with its example (admin only)", tags = {
      GenericConnectorDef.TABNAME })
  @PostMapping(value = "/gtnet/check", consumes = APPLICATION_JSON_VALUE, produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<ConnectorCheckResult> checkConnectorOfPeer(@RequestBody final PeerCheckRequest request) {
    User user = checkAdmin();
    return ResponseEntity.ok(genericConnectorPeerService.check(request.connector(), request.examples(),
        request.idGenericConnector(), user));
  }

  @Operation(summary = "Take over a connector of a GTNet peer as an inactive one (admin only)", tags = {
      GenericConnectorDef.TABNAME })
  @PostMapping(value = "/gtnet", consumes = APPLICATION_JSON_VALUE, produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GenericConnectorDef> takeOverConnectorOfPeer(@RequestBody final PeerTakeOverRequest request)
      throws Exception {
    User user = checkAdmin();
    return ResponseEntity.ok(genericConnectorPeerService.takeOver(request.connector(), request.readableName(),
        request.description(), user));
  }

  /**
   * Updates an own connector with the definition of a peer. An activated connector is loaded again after the commit;
   * when that fails, the update stays saved and the answer says so.
   */
  @Operation(summary = "Update an own connector with the definition of a GTNet peer (admin only)", tags = {
      GenericConnectorDef.TABNAME })
  @PutMapping(value = "/gtnet/{id}", consumes = APPLICATION_JSON_VALUE, produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<PeerUpdateResult> updateWithConnectorOfPeer(@PathVariable final Integer id,
      @RequestBody final PeerUpdateRequest request) throws Exception {
    User user = checkAdmin();
    GenericConnectorDef saved = genericConnectorPeerService.update(request.connector(), id, request.ownFingerprint(),
        user);
    boolean loaded = true;
    if (saved.isActivated()) {
      genericFeedConnectorFactory.reload();
      loaded = genericFeedConnectorFactory.getRegisteredConnectors().stream()
          .anyMatch(connector -> connector.getShortID().equals(saved.getShortId()));
    }
    populateInstrumentCount(saved);
    return ResponseEntity.ok(new PeerUpdateResult(saved, loaded));
  }

  /** Answers a refused definition like any other violated rule, with the field it concerns. */
  @ExceptionHandler(ConnectorDraftException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ErrorWrapper connectorDraftRefused(ConnectorDraftException ex) {
    DataViolationException violation = new DataViolationException();
    violation.addDataViolation(ex.getPath() == null ? GenericConnectorDef.TABNAME : ex.getPath(), ex.getMessageKey(),
        ex.getMessageArgs(), false);
    return new ErrorWrapper(RestHelper.createValidationError(violation, messages));
  }

  private User checkAdmin() {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (user.getMostPrivilegedRole() != Role.ROLE_ADMIN) {
      throw new SecurityException("Admin access required");
    }
    return user;
  }

  private void populateInstrumentCount(GenericConnectorDef def) {
    String connectorId = BaseFeedConnector.ID_PREFIX + def.getShortId();
    def.setInstrumentCount(securityJpaRepository.countByAnyConnectorId(connectorId)
        + currencypairJpaRepository.countByAnyConnectorId(connectorId));
  }
}
