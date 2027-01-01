package grafiosch.entities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.gnet.AcceptRequestTypes;

/** Taking over the information types of the GTNet editor into the stored domain. */
class GNetEntityMergeTest {

  private static final byte STORED_KIND = 3;
  private static final byte OTHER_KIND = 4;

  private GNet stored;
  private GNetEntity storedEntity;

  @BeforeEach
  void setUp() {
    stored = new GNet();
    storedEntity = entity(41, STORED_KIND, AcceptRequestTypes.AC_OPEN, 300);
    stored.getGnetEntities().add(storedEntity);
  }

  @Test
  @DisplayName("A stored kind that arrives without id changes its row and does not replace it")
  void storedKindWithoutId() {
    stored.setGnetEntities(List.of(entity(null, STORED_KIND, AcceptRequestTypes.AC_CLOSED, 500)));

    assertEquals(1, stored.getGnetEntities().size());
    assertSame(storedEntity, stored.getGnetEntities().getFirst());
    assertEquals(41, storedEntity.getIdGNetEntity());
    assertEquals(AcceptRequestTypes.AC_CLOSED, storedEntity.getAcceptRequest());
    assertEquals(500, storedEntity.getMaxLimit().intValue());
  }

  @Test
  @DisplayName("A new kind is added, a missing kind is removed")
  void newAndMissingKind() {
    stored.setGnetEntities(List.of(entity(null, OTHER_KIND, AcceptRequestTypes.AC_OPEN, 300)));

    assertTrue(stored.getEntityByKind(STORED_KIND).isEmpty());
    assertNull(stored.getEntityByKind(OTHER_KIND).orElseThrow().getIdGNetEntity());
  }

  private static GNetEntity entity(Integer id, byte kind, AcceptRequestTypes acceptRequest, int maxLimit) {
    GNetEntity entity = new GNetEntity();
    entity.setIdGNetEntity(id);
    entity.setEntityKindValue(kind);
    entity.setAcceptRequest(acceptRequest);
    entity.setMaxLimit((short) maxLimit);
    return entity;
  }
}
