package grafiosch.service;

import java.io.IOException;
import java.lang.module.ModuleDescriptor.Version;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import grafiosch.dto.ReleaseUpdate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Knows the newest published GitHub release of the application, so that the main administrator learns about an update
 * when signing in.
 *
 * <p>
 * GitHub is asked shortly after the start and then once a day, never during a login: a slow or unreachable GitHub must
 * not delay anybody. The answer is kept in memory only, because a restart asks again anyway. The repository is a
 * deployment property of the application; without it nothing is ever requested.
 * </p>
 */
@Service
public class ReleaseCheckService {

  /** The images of a release are built after its publication, so a release is announced only when it is this old. */
  static final Duration MIN_AGE = Duration.ofHours(6);

  private static final Logger log = LoggerFactory.getLogger(ReleaseCheckService.class);
  private static final Duration TIMEOUT = Duration.ofSeconds(10);
  private static final Pattern TAG = Pattern.compile("[vV]?(\\d+(?:\\.\\d+)*)");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final String repository;
  private final String installedVersion;
  private volatile Release latest;

  /**
   * @param repository       GitHub repository as {@code owner/name}; empty switches the check off
   * @param installedVersion version of the running application
   */
  public ReleaseCheckService(@Value("${g.release.check.repository:}") String repository,
      @Value("${info.version:}") String installedVersion) {
    this.repository = repository.trim();
    this.installedVersion = installedVersion.trim();
  }

  /** A failed request keeps the release known so far; the next run asks again. */
  @Scheduled(initialDelayString = "PT2M", fixedDelayString = "PT24H")
  public void loadLatestRelease() {
    if (repository.isEmpty()) {
      return;
    }
    try (HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NORMAL)
        .build()) {
      HttpRequest request = HttpRequest
          .newBuilder(URI.create("https://api.github.com/repos/" + repository + "/releases/latest")).timeout(TIMEOUT)
          .header("Accept", "application/vnd.github+json").build();
      HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() == 200) {
        latest = parse(response.body());
      } else {
        log.info("The latest release of {} could not be read, HTTP status {}", repository, response.statusCode());
      }
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    } catch (IOException | RuntimeException e) {
      log.info("The latest release of {} could not be read: {}", repository, e.toString());
    }
  }

  /**
   * The release to announce at a login; reads only what the last request has left in memory.
   *
   * @return the newest release when it is newer than the installed version and old enough to be installed
   */
  public Optional<ReleaseUpdate> getUpdate() {
    return findUpdate(latest, installedVersion, repository, Instant.now());
  }

  static Optional<ReleaseUpdate> findUpdate(Release release, String installedVersion, String repository, Instant now) {
    if (release == null || release.publishedAt().plus(MIN_AGE).isAfter(now)
        || !isNewer(release.version(), installedVersion)) {
      return Optional.empty();
    }
    return Optional.of(new ReleaseUpdate(release.version(), installedVersion,
        "https://github.com/" + repository + "/releases/tag/" + release.tag()));
  }

  /**
   * Reads the answer of GitHub.
   *
   * @return the release, or null when its tag is not a version number
   */
  static Release parse(String body) {
    JsonNode node = JSON.readTree(body);
    String tag = node.path("tag_name").asString("");
    Matcher matcher = TAG.matcher(tag);
    return matcher.matches() ? new Release(tag, matcher.group(1), Instant.parse(node.path("published_at").asString("")))
        : null;
  }

  /** Compares number by number, so 0.40.10 follows 0.40.9 and 0.40.7.1 follows 0.40.7. */
  private static boolean isNewer(String version, String installedVersion) {
    try {
      return Version.parse(version).compareTo(Version.parse(installedVersion)) > 0;
    } catch (IllegalArgumentException _) {
      // A development start without the version filtered in by Maven
      return false;
    }
  }

  record Release(String tag, String version, Instant publishedAt) {
  }
}
