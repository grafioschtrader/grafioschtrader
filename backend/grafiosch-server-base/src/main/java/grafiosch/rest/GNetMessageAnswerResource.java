package grafiosch.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import grafiosch.entities.GNetMessageAnswer;
import grafiosch.repository.GNetMessageAnswerJpaRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping(RequestMappings.GTNET_MESSAGE_ANSWER_MAP)
@Tag(name = RequestMappings.GTNET_MESSAGE_ANSWER, description = "Controller for GTNet message answer auto-response rules")
public class GNetMessageAnswerResource extends UpdateCreateResource<GNetMessageAnswer> {

  @Autowired
  private GNetMessageAnswerJpaRepository gnetMessageAnswerJpaRepository;

  @Override
  protected UpdateCreateJpaRepository<GNetMessageAnswer> getUpdateCreateJpaRepository() {
    return gnetMessageAnswerJpaRepository;
  }

  @Operation(summary = "Returns all GTNet message answer rules", description = "Retrieves all configured auto-response rules for GTNet messages")
  @GetMapping(produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<GNetMessageAnswer>> getAllGNetMessageAnswers() {
    return new ResponseEntity<>(gnetMessageAnswerJpaRepository.findAll(), HttpStatus.OK);
  }

  @Operation(summary = "Deletes a GTNet message answer rule", description = "Removes an auto-response rule by its ID")
  @DeleteMapping(value = "/{idGNetMessageAnswer}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Void> deleteGNetMessageAnswer(@PathVariable final Integer idGNetMessageAnswer) {
    gnetMessageAnswerJpaRepository.deleteById(idGNetMessageAnswer);
    return ResponseEntity.noContent().build();
  }
}
