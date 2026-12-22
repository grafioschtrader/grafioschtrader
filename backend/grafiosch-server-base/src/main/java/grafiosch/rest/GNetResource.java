package grafiosch.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMaintenanceWindow;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetMessageSubmissionService;
import grafiosch.gnet.model.GNetMessageAttemptView;
import grafiosch.gnet.model.GNetWithMessages;
import grafiosch.gnet.model.MsgRequest;
import grafiosch.gnet.model.MultiTargetMsgRequest;
import grafiosch.repository.GNetJpaRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

@RestController
@RequestMapping(RequestMappings.GTNET_MAP)
@Tag(name = RequestMappings.GTNET, description = "Controller for gtnet")
public class GNetResource extends UpdateCreateResource<GNet> {

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private GNetMessageSubmissionService messageSubmissionService;

  @Operation(summary = "Returns all existing GTNet entires", description = "", tags = { RequestMappings.GTNET })
  @GetMapping(value = "/gtnetwithmessage", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GNetWithMessages> getAllGNetsWithMessages() {
    return new ResponseEntity<>(gnetJpaRepository.getAllGNetsWithMessages(), HttpStatus.OK);
  }

  @Operation(summary = "Client produces a message and wants to send it to other participants", description = "", tags = {
      RequestMappings.GTNET })
  @PostMapping(value = "/submitmsg", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GNetWithMessages> submitMsg(@Valid @RequestBody final MsgRequest msgRequest) {
    return new ResponseEntity<>(messageSubmissionService.submitMsg(msgRequest), HttpStatus.OK);
  }

  @Operation(summary = "Client sends an admin message to multiple selected targets", description = "Creates one message and queues delivery to all selected targets via background job", tags = {
      RequestMappings.GTNET })
  @PostMapping(value = "/submitmsgmulti", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GNetWithMessages> submitMsgToMultiple(
      @Valid @RequestBody final MultiTargetMsgRequest multiTargetMsgRequest) {
    return new ResponseEntity<>(messageSubmissionService.submitMsgToMultiple(multiTargetMsgRequest), HttpStatus.OK);
  }

  @Operation(summary = "Returns messages for a specific GTNet domain (lazy loading)", description = "Used when expanding a row in the GTNet setup table", tags = {
      RequestMappings.GTNET })
  @GetMapping(value = "/messages/{idGNet}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<GNetMessage>> getMessagesByIdGNet(@PathVariable Integer idGNet) {
    return new ResponseEntity<>(gnetJpaRepository.getMessagesByIdGNet(idGNet), HttpStatus.OK);
  }

  @Operation(summary = "Returns the announced maintenance windows of a GTNet domain", description = "Used when the maintenance panel of an expanded row in the GTNet setup table is opened", tags = {
      RequestMappings.GTNET })
  @GetMapping(value = "/maintenancewindows/{idGNet}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<GNetMaintenanceWindow>> getMaintenanceWindowsByIdGNet(@PathVariable Integer idGNet) {
    return new ResponseEntity<>(gnetJpaRepository.getMaintenanceWindowsByIdGNet(idGNet), HttpStatus.OK);
  }

  @Operation(summary = "Returns per-target delivery outcomes for messages stored under a GTNet domain", description = "Administrator-only lazy-loading endpoint for the delivery-attempt panel", tags = {
      RequestMappings.GTNET })
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping(value = "/messageattempts/{idGNet}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<GNetMessageAttemptView>> getMessageAttemptsByIdGNet(@PathVariable Integer idGNet) {
    return new ResponseEntity<>(gnetJpaRepository.getMessageAttemptsByIdGNet(idGNet), HttpStatus.OK);
  }

  @Operation(summary = "Deletes a batch of GTNet messages", description = "Validates that all messages are deletable and cascade-deletes responses", tags = {
      RequestMappings.GTNET })
  @PostMapping(value = "/deletemessagebatch", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Void> deleteMessageBatch(@RequestBody List<Integer> idGNetMessageList) {
    gnetJpaRepository.deleteMessageBatch(idGNetMessageList);
    return ResponseEntity.ok().build();
  }

  @Operation(summary = "Deletes a GTNet server entry and all dependent data", description = "Validates that the entry is not the local server and has no pending RR messages before cascade-deleting", tags = {
      RequestMappings.GTNET })
  @DeleteMapping(value = "/{idGNet}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Void> deleteGNet(@PathVariable final Integer idGNet) {
    gnetJpaRepository.deleteGNet(idGNet);
    return ResponseEntity.noContent().build();
  }

  @Operation(summary = "Triggers an immediate online-status check for a single GTNet peer", description = "Sends a ping to the peer when the outbound handshake is complete and returns the updated "
      + "GTNet entry. Peers without tokenRemote are set to SOS_UNKNOWN. The local entry is returned unchanged.", tags = {
          RequestMappings.GTNET })
  @PreAuthorize("hasRole('ADMIN')")
  @PostMapping(value = "/{idGNet}/checkstatus", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GNet> checkPeerStatus(@PathVariable final Integer idGNet) {
    return new ResponseEntity<>(gnetJpaRepository.checkPeerStatusNow(idGNet), HttpStatus.OK);
  }

  @Operation(summary = "Clears the tokens shared with one GTNet peer so it can handshake again", description = "Admin-only. Re-admits a peer that lost its own copy of the tokens and is therefore refused with "
      + "HANDSHAKE_ALREADY_ESTABLISHED. The peer row, its messages, its exchange kinds and its settings are kept; "
      + "only the credentials are dropped and the peer is left SOS_UNKNOWN until it handshakes again.", tags = {
          RequestMappings.GTNET })
  @PreAuthorize("hasRole('ADMIN')")
  @PostMapping(value = "/{idGNet}/resethandshake", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<GNetWithMessages> resetHandshake(@PathVariable final Integer idGNet) {
    return new ResponseEntity<>(gnetJpaRepository.resetHandshake(idGNet), HttpStatus.OK);
  }

  @Override
  protected UpdateCreateJpaRepository<GNet> getUpdateCreateJpaRepository() {
    return gnetJpaRepository;
  }

}
