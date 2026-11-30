package grafiosch.gnet.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import grafiosch.entities.GNet;
import grafiosch.gnet.GNetServerOnlineStatusTypes;
import grafiosch.gnet.m2m.model.GNetPublicDTO;
import grafiosch.repository.GNetJpaRepository;
import tools.jackson.databind.ObjectMapper;

class GNetServerListImporterTest {

  private final GNetJpaRepository gnetJpaRepository = mock(GNetJpaRepository.class);
  private final ObjectMapper objectMapper = new ObjectMapper();
  private final GNetServerListImporter importer = new GNetServerListImporter();

  GNetServerListImporterTest() {
    ReflectionTestUtils.setField(importer, "gnetJpaRepository", gnetJpaRepository);
  }

  @Test
  void addsUnknownServerEvenWhenOwnEntryForbidsServerCreation() {
    GNet me = gnet("https://me", null);
    me.setAllowServerCreation(false);

    var result = importer.importServerList(me, "https://peer",
        objectMapper.valueToTree(List.of(dto(gnet("https://new", null)))), objectMapper);

    ArgumentCaptor<GNet> saved = ArgumentCaptor.forClass(GNet.class);
    verify(gnetJpaRepository).save(saved.capture());
    assertThat(saved.getValue().getDomainRemoteName()).isEqualTo("https://new");
    assertThat(saved.getValue().isAllowServerCreation()).isFalse();
    assertThat(saved.getValue().getServerOnline()).isEqualTo(GNetServerOnlineStatusTypes.SOS_UNKNOWN);
    assertThat(result).isEqualTo(new GNetServerListImporter.ImportResult(1, 0, 0, 0));
  }

  @Test
  void skipsOwnEntryAndKeepsNewerLocalData() {
    GNet me = gnet("https://me", null);
    LocalDateTime now = LocalDateTime.now();
    GNet known = gnet("https://known", now);
    known.setTimeZone("Europe/Zurich");
    when(gnetJpaRepository.findByDomainRemoteName("https://known")).thenReturn(known);
    GNet remoteView = gnet("https://known", now.minusDays(1));
    remoteView.setTimeZone("UTC");

    var result = importer.importServerList(me, "https://peer",
        objectMapper.valueToTree(List.of(dto(gnet("https://me", null)), dto(remoteView))), objectMapper);

    verify(gnetJpaRepository, never()).save(any());
    assertThat(known.getTimeZone()).isEqualTo("Europe/Zurich");
    assertThat(result).isEqualTo(new GNetServerListImporter.ImportResult(0, 0, 1, 1));
  }

  private GNet gnet(String domain, LocalDateTime lastModified) {
    GNet gnet = new GNet();
    gnet.setDomainRemoteName(domain);
    gnet.setTimeZone("UTC");
    gnet.setSpreadCapability(true);
    if (lastModified != null) {
      gnet.setLastModifiedTime(lastModified);
    }
    return gnet;
  }

  private GNetPublicDTO dto(GNet gnet) {
    return new GNetPublicDTO(gnet);
  }
}
