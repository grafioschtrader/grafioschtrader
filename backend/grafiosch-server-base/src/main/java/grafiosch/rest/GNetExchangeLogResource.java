package grafiosch.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import grafiosch.gnet.IExchangeKindType;
import grafiosch.gnet.model.GNetExchangeLogTreeDTO;
import grafiosch.repository.GNetExchangeLogJpaRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * REST resource for GTNet exchange log statistics.
 */
@RestController
@RequestMapping(RequestMappings.GTNETEXCHANGELOG_MAP)
@Tag(name = "GNetExchangeLog", description = "GTNet exchange statistics and monitoring")
public class GNetExchangeLogResource {

  @Autowired
  private GNetExchangeLogJpaRepository gnetExchangeLogJpaRepository;

  /**
   * Returns the hierarchical exchange log tree for a specific GTNet and entity kind.
   *
   * @param idGNet     the GTNet identifier
   * @param entityKind the entity kind (e.g., LAST_PRICE, HISTORICAL_PRICES, SECURITY_METADATA)
   * @return tree structure with supplier and consumer statistics
   */
  @GetMapping(value = "/tree/{idGNet}", produces = APPLICATION_JSON_VALUE)
  @Operation(summary = "Get exchange log tree for a specific GTNet")
  public ResponseEntity<GNetExchangeLogTreeDTO> getExchangeLogTree(@PathVariable Integer idGNet,
      @RequestParam IExchangeKindType entityKind) {
    GNetExchangeLogTreeDTO tree = gnetExchangeLogJpaRepository.getExchangeLogTree(idGNet, entityKind);
    if (tree == null) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok(tree);
  }

  /**
   * Returns exchange log trees for all GTNet peers that have log data for the specified entity kind.
   *
   * @param entityKind the entity kind (e.g., LAST_PRICE, HISTORICAL_PRICES, SECURITY_METADATA)
   * @return list of tree structures, one per GTNet with communication enabled for this entity kind
   */
  @GetMapping(value = "/trees", produces = APPLICATION_JSON_VALUE)
  @Operation(summary = "Get exchange log trees for all GTNet peers")
  public ResponseEntity<List<GNetExchangeLogTreeDTO>> getAllExchangeLogTrees(
      @RequestParam IExchangeKindType entityKind) {
    return ResponseEntity.ok(gnetExchangeLogJpaRepository.getAllExchangeLogTrees(entityKind));
  }
}
