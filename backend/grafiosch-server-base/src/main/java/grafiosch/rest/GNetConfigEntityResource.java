package grafiosch.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import grafiosch.entities.GNetConfigEntity;
import grafiosch.entities.User;
import grafiosch.repository.GNetConfigEntityJpaRepository;
import grafiosch.repository.GNetEntityJpaRepositoryBase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

/**
 * REST controller for managing GNetConfigEntity. Only update operations are supported - entities are created by the
 * system when exchange requests are accepted (GT_NET_UPDATE_SERVERLIST_ACCEPT_S).
 *
 * Only administrators can edit GNetConfigEntity. Editable fields: useDetailLog, consumerUsage
 */
@RestController
@RequestMapping(RequestMappings.GTNETCONFIGENTITY_MAP)
@Tag(name = RequestMappings.GTNETCONFIGENTITY, description = "Controller for GTNet entity configuration")
public class GNetConfigEntityResource extends UpdateCreate<GNetConfigEntity> {

  @Autowired
  private GNetConfigEntityJpaRepository gnetConfigEntityJpaRepository;

  @Autowired
  private GNetEntityJpaRepositoryBase gnetEntityJpaRepository;

  @Override
  protected UpdateCreateJpaRepository<GNetConfigEntity> getUpdateCreateJpaRepository() {
    return gnetConfigEntityJpaRepository;
  }

  /**
   * Allows upsert: if the GNetConfigEntity does not exist yet but the parent GNetEntity does, create the config entity
   * instead of returning 404. The incoming object carries the parent only as an id, so the association that
   * {@code @MapsId} derives the primary key from has to be set here - this is the one place a configuration is built
   * without going through {@code GNetEntity.setGNetConfigEntity}.
   */
  @Override
  protected ResponseEntity<GNetConfigEntity> updateSpecialEntity(User user, GNetConfigEntity entity) throws Exception {
    GNetConfigEntity existingEntity = gnetConfigEntityJpaRepository.findById(entity.getId()).orElse(null);
    if (existingEntity == null && gnetEntityJpaRepository.existsById(entity.getIdGNetEntity())) {
      // Parent entity exists but config entity does not — allow creation
      entity.setGnetEntity(gnetEntityJpaRepository.getReferenceById(entity.getIdGNetEntity()));
    } else if (existingEntity == null) {
      return ResponseEntity.notFound().build();
    }
    return updateSaveEntity(entity, existingEntity);
  }

  /**
   * Updates a GNetConfigEntity. Only useDetailLog and consumerUsage can be modified. Restricted to administrators only.
   */
  @Operation(summary = "Update GNetConfigEntity configuration", description = "Updates useDetailLog and consumerUsage for an existing GNetConfigEntity. Admin only.", tags = {
      RequestMappings.GTNETCONFIGENTITY })
  @PreAuthorize("hasRole('ADMIN')")
  @PutMapping(produces = APPLICATION_JSON_VALUE)
  @Override
  public ResponseEntity<GNetConfigEntity> update(@Valid @RequestBody final GNetConfigEntity entity) throws Exception {
    return updateEntity(entity);
  }

}
