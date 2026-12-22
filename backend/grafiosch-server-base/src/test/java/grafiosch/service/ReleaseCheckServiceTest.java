package grafiosch.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Instant;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import grafiosch.dto.ReleaseUpdate;

class ReleaseCheckServiceTest {

  private static final String REPOSITORY = "grafioschtrader/grafioschtrader";
  /** Shortened answer of GitHub for the release V0.40.7.1. */
  private static final String ANSWER = """
      {"html_url": "https://github.com/grafioschtrader/grafioschtrader/releases/tag/V0.40.7.1",
       "tag_name": "V0.40.7.1", "draft": false, "prerelease": false, "published_at": "2026-12-11T06:57:27Z"}""";
  private static final Instant NEXT_DAY = Instant.parse("2026-12-12T06:57:27Z");

  @ParameterizedTest(name = "installed {0}, announced {1}")
  @CsvSource({ "0.40.7, true", "0.40.6, true", "0.9.12, true", "0.40.7.1-SNAPSHOT, true", "0.40.7.1, false",
      "0.40.10, false", "0.41.0, false", "@project.version@, false", "'', false" })
  @DisplayName("Only a release newer than the installed version is announced")
  void announcesOnlyNewerRelease(String installed, boolean announced) {
    Optional<ReleaseUpdate> expected = announced ? Optional.of(new ReleaseUpdate("0.40.7.1", installed,
        "https://github.com/grafioschtrader/grafioschtrader/releases/tag/V0.40.7.1")) : Optional.empty();
    assertEquals(expected,
        ReleaseCheckService.findUpdate(ReleaseCheckService.parse(ANSWER), installed, REPOSITORY, NEXT_DAY));
  }

  @Test
  @DisplayName("A release is announced only when its images had time to be built")
  void waitsForTheImages() {
    var release = ReleaseCheckService.parse(ANSWER);
    assertEquals(false, ReleaseCheckService
        .findUpdate(release, "0.40.7", REPOSITORY, Instant.parse("2026-12-11T12:57:26Z")).isPresent());
    assertEquals(true, ReleaseCheckService
        .findUpdate(release, "0.40.7", REPOSITORY, Instant.parse("2026-12-11T12:57:27Z")).isPresent());
  }

  @Test
  @DisplayName("A tag that is not a version number is ignored")
  void ignoresOtherTags() {
    assertNull(ReleaseCheckService.parse("{\"tag_name\": \"Latest\", \"published_at\": \"2026-12-11T06:57:27Z\"}"));
  }
}
