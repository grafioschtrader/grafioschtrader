package grafioschtrader.connector.sector;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

import grafioschtrader.GlobalConstants;
import grafioschtrader.connector.fundamental.FundamentalFeedSupport;
import grafioschtrader.connector.fundamental.FundamentalFeedSupport.HttpAnswer;
import grafioschtrader.connector.sector.EquityIssueKey.Listing;
import grafioschtrader.connector.sector.FinanceDatabaseIndex.Match;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/**
 * Downloads the equity files of the requested markets at one Git commit. A complete new index replaces the previous one
 * atomically, and the files of the previous commit are deleted then. Resolving a listing and classifying an issue only
 * consult the in-memory index.
 */
@Component
public class FinanceDatabaseSectorConnector implements IEquitySectorConnector {

  private static final Logger log = LoggerFactory.getLogger(FinanceDatabaseSectorConnector.class);
  private static final String SHA = "[a-f0-9]{40}";
  private static final String REVISION = "https://api.github.com/repos/JerBouma/FinanceDatabase/commits/main";
  private static final String RAW = "https://raw.githubusercontent.com/JerBouma/FinanceDatabase";
  // Several files can cover the same MIC. All of them must agree before a listing identifies an issue.
  private static final String EXCHANGES = """
      XAMS:AMS AQXE:AQS XASE:ASE XASX:ASX ASEX:ATH XBER:BER XBRU:BRU XBOM:BSE BATS:BTS XBUD:BUD XBUE:BUE XBOG:BVC
      XCAI:CAI BVCA:CCS XCNQ:CNQ XCSE:CPH XCOL:CSE XDFM:DFM DSMD:DOH XDUS:DUS XSWX:EBS XFKA:FKA XFRA:FRA XETR:GER
      XHAM:HAM XHAN:HAN XHEL:HEL XHKG:HKG XICE:ICE XLON:IOB XDUB:ISE XIST:IST XIDX:JKT XJSE:JNB XJPX:JPX XKLS:KLS
      XKOS:KOE XKRX:KSC XKUW:KUW XLIS:LIS XLIT:LIT XLON:LSE XMAD:MCE MISX:MCX XMEX:MEX XMIL:MIL XMUN:MUN XNAI:NAI
      XNAS:NCM NEOE:NEO XNAS:NGM XNAS:NMS XNSE:NSE XNSE:NSI XNYS:NYQ XNZE:NZE OTCM:OEM OTCM:OID OTCM:OQB OTCM:OQX
      XOSL:OSL XPAR:PAR ARCX:PCX OTCM:PNK XPRA:PRA XRIS:RIS BVMF:SAO XSAP:SAP XSAT:SAT XSAU:SAU XSES:SES XBKK:SET
      XSGO:SGO XSHG:SHH XSHE:SHZ XSTO:STO XSTU:STU XTAI:TAI XTAL:TAL ETLX:TLO XTAE:TLV XTSE:TOR ROCO:TWO XTSX:VAN
      XWBO:VIE XWAR:WSE
      """;

  private final SectorSources sources;
  private final Path directory;
  private volatile FinanceDatabaseIndex index = new FinanceDatabaseIndex();
  private volatile String version;
  private Set<String> loaded = Set.of();

  public FinanceDatabaseSectorConnector(SectorSources sources,
      @Value("${gt.sector.findb.dir:${java.io.tmpdir}/gt-sector-findb}") String directory) {
    this.sources = sources;
    this.directory = Path.of(directory);
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.FINDB;
  }

  @Override
  public boolean isAvailable() {
    return sources.includes(getSectorSource());
  }

  @Override
  public boolean supports(EquityIssueKey key) {
    return key.isin() != null || !key.listings().isEmpty();
  }

  @Override
  public Duration getPause() {
    return Duration.ofMillis(600);
  }

  /**
   * Prepares the offline lookup before opening any write transaction.
   *
   * @param markets MICs of public securities and their constituents
   * @return commit SHA for the source version, null if no market was requested
   * @throws IOException          when a download fails
   * @throws InterruptedException when the load was cancelled
   */
  public synchronized String refresh(Set<String> markets) throws IOException, InterruptedException {
    if (!isAvailable() || markets.isEmpty()) {
      return null;
    }
    Set<String> exchanges = new TreeSet<>();
    for (String pair : EXCHANGES.split("\\s+")) {
      if (markets.contains(pair.substring(0, 4))) {
        exchanges.add(pair.substring(5));
      }
    }
    if (exchanges.isEmpty()) {
      return null;
    }
    var head = FundamentalFeedSupport.parse(download(REVISION));
    String sha = head == null ? null : FundamentalFeedSupport.text(head, "/sha");
    if (sha == null || !sha.matches(SHA)) {
      throw new IOException("Missing FinanceDatabase revision");
    }
    if (sha.equals(version) && loaded.containsAll(exchanges)) {
      return version;
    }
    if (sha.equals(version)) {
      exchanges.addAll(loaded);
    }
    Path revision = Files.createDirectories(directory.resolve(sha));
    for (String code : exchanges) {
      Path file = revision.resolve(code + ".csv");
      if (!Files.isRegularFile(file)) {
        downloadEquities(sha, code, file);
      }
    }
    loadIndex(sha, exchanges);
    Files.writeString(directory.resolve("current"), sha);
    deleteOtherRevisions(sha);
    return sha;
  }

  /**
   * One revision takes up to 111 MB and a new one arrives almost every week. Only directories named like a commit are
   * deleted. A failure leaves the new index in use, and the next refresh tries again.
   */
  private void deleteOtherRevisions(String sha) {
    try (DirectoryStream<Path> revisions = Files.newDirectoryStream(directory,
        path -> Files.isDirectory(path) && path.getFileName().toString().matches(SHA) && !path.endsWith(sha))) {
      for (Path revision : revisions) {
        FileSystemUtils.deleteRecursively(revision);
      }
    } catch (IOException | DirectoryIteratorException e) {
      log.warn("Old FinanceDatabase revisions in {} could not be deleted", directory, e);
    }
  }

  /** Reads the last complete local snapshot after startup, even when only private holdings are due. */
  public synchronized void loadCached() throws IOException {
    Path current = directory.resolve("current");
    if (!isAvailable() || version != null || !Files.isRegularFile(current)) {
      return;
    }
    String sha = Files.readString(current).strip();
    if (!sha.matches(SHA)) {
      throw new IOException("Invalid cached FinanceDatabase revision");
    }
    Set<String> exchanges = new TreeSet<>();
    for (String pair : EXCHANGES.split("\\s+")) {
      String code = pair.substring(5);
      if (Files.isRegularFile(directory.resolve(sha).resolve(code + ".csv"))) {
        exchanges.add(code);
      }
    }
    loadIndex(sha, exchanges);
  }

  private void loadIndex(String sha, Set<String> exchanges) {
    FinanceDatabaseIndex next = new FinanceDatabaseIndex();
    for (String code : exchanges) {
      next.read(directory.resolve(sha).resolve(code + ".csv"));
    }
    index = next;
    version = sha;
    loaded = Set.copyOf(exchanges);
  }

  private void downloadEquities(String sha, String code, Path path) throws IOException, InterruptedException {
    Thread.sleep(getPause());
    String csv = download(RAW + "/%s/database/equities/%s.csv".formatted(sha, code));
    if (!csv.startsWith("symbol,") && !csv.startsWith("\uFEFFsymbol,")) {
      throw new IOException("Unexpected FinanceDatabase header for " + code);
    }
    Path temp = Files.createTempFile(path.getParent(), code, ".tmp");
    try {
      Files.writeString(temp, csv);
      Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  /** Replaced by tests, which must not contact GitHub. */
  String download(String url) throws IOException, InterruptedException {
    HttpAnswer response = FundamentalFeedSupport.get(url, Map.of("User-Agent", GlobalConstants.USER_AGENT_HTTPCLIENT));
    if (response.status() != 200) {
      throw new IOException("FinanceDatabase HTTP " + response.status());
    }
    return response.body();
  }

  /** Independent evidence when an Eulerpool position has an ISIN but no asset type. */
  public boolean containsEquity(String isin) {
    return isAvailable() && index.containsEquity(isin);
  }

  /** Returns the unique matching ISIN, if known. Ambiguity prevents even a provisional listing being created. */
  public ListingMatch resolve(Listing listing, String isin) {
    if (!isAvailable()) {
      return new ListingMatch(isin, false);
    }
    Match match = index.match(new EquityIssueKey(isin, List.of(listing), null));
    return new ListingMatch(match.isin(), match.ambiguous());
  }

  /** An ambiguous key and a key with no match require different handling by the identity resolver. */
  public record ListingMatch(String isin, boolean ambiguous) {
  }

  @Override
  public ClassificationAnswer classify(EquityIssueKey key) {
    if (!isAvailable() || version == null) {
      return SectorResponse.failure(SectorOutcome.SKIPPED, "sector", "No local index", 0);
    }
    Match match = index.match(key);
    if (match.ambiguous()) {
      return SectorResponse.failure(SectorOutcome.INVALID, "sector", "Ambiguous equity", 0);
    }
    return new ClassificationAnswer(match.sector() == null ? SectorOutcome.NOT_FOUND : SectorOutcome.VALID, "sector",
        match.sector(), null, match.country(), null, null, 0);
  }
}
