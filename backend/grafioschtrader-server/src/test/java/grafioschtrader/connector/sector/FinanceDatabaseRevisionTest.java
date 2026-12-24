package grafioschtrader.connector.sector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import grafioschtrader.config.FeatureConfig;

/** Files of FinanceDatabase on disk when a new revision replaces the previous one. GitHub is simulated. */
class FinanceDatabaseRevisionTest {

  private static final String FIRST = "a".repeat(40);
  private static final String SECOND = "b".repeat(40);
  private static final Set<String> MARKETS = Set.of("XSWX");

  @TempDir
  Path directory;

  private String head = FIRST;
  private boolean broken;

  @Test
  @DisplayName("A new revision deletes the files of the previous one and leaves everything else alone")
  void newRevisionReplacesFiles() throws Exception {
    var connector = connector();
    connector.refresh(MARKETS);
    assertThat(directory.resolve(FIRST).resolve("EBS.csv")).exists();
    Path foreign = Files.createDirectories(directory.resolve("notes"));

    head = SECOND;
    assertThat(connector.refresh(MARKETS)).isEqualTo(SECOND);

    assertThat(directory.resolve(FIRST)).doesNotExist();
    assertThat(directory.resolve(SECOND).resolve("EBS.csv")).exists();
    assertThat(foreign).exists();
    assertThat(knownAfterRestart()).isTrue();
  }

  @Test
  @DisplayName("A failed download keeps the previous revision usable")
  void failedDownloadKeepsFiles() throws Exception {
    var connector = connector();
    connector.refresh(MARKETS);

    head = SECOND;
    broken = true;
    assertThatThrownBy(() -> connector.refresh(MARKETS)).isInstanceOf(IOException.class);

    assertThat(directory.resolve(FIRST).resolve("EBS.csv")).exists();
    assertThat(knownAfterRestart()).isTrue();
  }

  /** A new instance has nothing in memory, so it depends on the files left on disk. */
  private boolean knownAfterRestart() throws IOException {
    var restarted = connector();
    restarted.loadCached();
    return restarted.containsEquity("CH0012032048");
  }

  private FinanceDatabaseSectorConnector connector() {
    var features = new FeatureConfig();
    features.setSector(true);
    return new FinanceDatabaseSectorConnector(new SectorSources(features, () -> Set.of("FINDB")),
        directory.toString()) {
      @Override
      String download(String url) throws IOException {
        if (url.startsWith("https://api.github.com/")) {
          return "{\"sha\":\"" + head + "\"}";
        }
        if (broken) {
          throw new IOException("FinanceDatabase HTTP 503");
        }
        return "symbol,name,sector,mic,country,isin,delisted\n"
            + "RO.SW,Roche Holding AG,Health Care,XSWX,Switzerland,CH0012032048,False\n";
      }
    };
  }
}
