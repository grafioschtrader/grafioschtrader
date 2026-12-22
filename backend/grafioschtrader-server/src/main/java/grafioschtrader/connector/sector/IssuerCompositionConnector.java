package grafioschtrader.connector.sector;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;

/**
 * Common rules of the issuer holdings connectors. A fund is supported only when its issuer is proven, either by an
 * issuer reference of this source or by the host of its product link. From the link only the identifier is read with a
 * fixed pattern; the connector builds the download URL itself and never requests the link. Private securities are never
 * requested.
 */
public abstract class IssuerCompositionConnector implements IFundCompositionConnector {
  /** Spacing of successive issuer requests, also between the two requests of one iShares fund. */
  static final Duration PAUSE = Duration.ofMillis(1200);
  private static final Pattern ISIN_PATH = Pattern.compile("/([A-Za-z]{2}[A-Za-z0-9]{9}[0-9])(?=[-/_.]|$)");
  private static final Pattern DECIMAL = Pattern.compile("[-+]?[0-9]*\\.?[0-9]+([eE][-+]?[0-9]+)?");
  private static final Set<String> MISSING = Set.of("", "-", "--", "N/A", "NA", "n/a");

  protected final SectorSources sources;
  protected final long maxBytes;

  protected IssuerCompositionConnector(SectorSources sources, long maxBytes) {
    this.sources = sources;
    this.maxBytes = maxBytes;
  }

  /** Verified identifier of the fund at the issuer and how it was obtained. */
  record Reference(String value, SectorMatchMethod method) {
  }

  /** Thrown by a parser when the answer cannot be read; the outcome travels to the attempt. */
  static class Rejection extends Exception {
    private static final long serialVersionUID = 1L;
    private final SectorOutcome outcome;

    Rejection(SectorOutcome outcome, String reason) {
      super(reason, null, false, false);
      this.outcome = outcome;
    }

    CompositionAnswer answer() {
      return SectorResponse.fundFailure(outcome, getMessage(), 200);
    }
  }

  @Override
  public boolean isAvailable() {
    return sources.includes(getSectorSource());
  }

  @Override
  public boolean supports(Security fund, SecuritySectorConfig config) {
    return fund.getIdTenantPrivate() == null && !IFundCompositionConnector.isCommodity(fund)
        && reference(fund, config) != null;
  }

  @Override
  public boolean supports(Security fund, SecuritySectorConfig config, String dataset) {
    return "commodity".equals(dataset)
        ? getDatasets().contains(dataset) && IFundCompositionConnector.publicCommodityFund(fund)
            && reference(fund, config) != null
        : "holdings".equals(dataset) && supports(fund, config);
  }

  @Override
  public Duration getPause() {
    return PAUSE;
  }

  @Override
  public CompositionAnswer load(Security fund, SecuritySectorConfig config) throws Exception {
    return load(fund, config, "holdings");
  }

  @Override
  public CompositionAnswer load(Security fund, SecuritySectorConfig config, String dataset) throws Exception {
    if (!isAvailable() || !supports(fund, config, dataset)) {
      return SectorResponse.fundFailure(SectorOutcome.SKIPPED, "No proven issuer", 0);
    }
    // A failure keeps the match method, so that a fund not found through its product link can be reported.
    Reference reference = reference(fund, config);
    SectorMatchMethod method = reference == null ? null : reference.method();
    try {
      return load(fund, reference).withMatchMethod(method);
    } catch (Rejection rejection) {
      return rejection.answer().withMatchMethod(method);
    }
  }

  /**
   * Loads the holdings of a fund whose issuer identifier was verified.
   *
   * @param fund      public fund
   * @param reference issuer identifier and how it was obtained
   * @return the answer with the original weight unit
   * @throws Rejection            when the answer cannot be used
   * @throws IOException          when the issuer cannot be reached
   * @throws InterruptedException when the run is cancelled
   */
  protected abstract CompositionAnswer load(Security fund, Reference reference)
      throws Rejection, IOException, InterruptedException;

  /** Hosts of a product link that prove this issuer. */
  protected abstract Set<String> hosts();

  /** Identifier in the path of a product link of one of the hosts, null when the fixed pattern does not match. */
  protected abstract String identifierInPath(String path);

  /** Normalised identifier of an issuer reference, null when it is not valid for this source. */
  protected abstract String validReference(String value);

  /** The Swiss fund centres of Amundi and L&G accept share class ISINs outside the United States. */
  static String nonUsIsin(String value) {
    String isin = EquityIdentifiers.validIsin(value);
    return isin == null || isin.startsWith("US") ? null : isin;
  }

  static String nonUsIsinInPath(String path) {
    return nonUsIsin(group(ISIN_PATH, path));
  }

  /**
   * An issuer reference of another source excludes this connector: the administrator has named a different issuer.
   *
   * @return the identifier, or null when the issuer is not proven
   */
  Reference reference(Security fund, SecuritySectorConfig config) {
    return referenceFromIdentifier(fund, config);
  }

  /** A verified issuer link without a usable identifier can also prove the issuer of the security's ISIN. */
  Reference referenceByIsin(Security fund, SecuritySectorConfig config) {
    Reference reference = referenceFromIdentifier(fund, config);
    if (reference != null || (config != null && config.getIssuerSource() != null)
        || linkPath(fund.getProductLink(), hosts(), true) == null) {
      return reference;
    }
    String isin = validReference(fund.getIsin());
    return isin == null ? null : new Reference(isin, SectorMatchMethod.ISIN);
  }

  private Reference referenceFromIdentifier(Security fund, SecuritySectorConfig config) {
    if (config != null && config.getIssuerSource() != null) {
      String value = config.getIssuerSource() == getSectorSource() && config.getIssuerRef() != null
          ? validReference(config.getIssuerRef())
          : null;
      return value == null ? null : new Reference(value, SectorMatchMethod.ISSUER_REF);
    }
    String path = linkPath(fund.getProductLink(), hosts());
    String value = path == null ? null : identifierInPath(path);
    return value == null ? null : new Reference(value, SectorMatchMethod.PRODUCT_LINK);
  }

  /**
   * @return the path of an HTTPS link on one of the hosts, null for any other link or an unreadable one
   */
  static String linkPath(String link, Set<String> hosts) {
    return linkPath(link, hosts, false);
  }

  /** Older HTTP links may prove an issuer, but are never used for a request. */
  static String linkPath(String link, Set<String> hosts, boolean allowHttp) {
    if (link == null || link.isBlank()) {
      return null;
    }
    try {
      URI uri = URI.create(link.strip());
      String host = uri.getHost();
      boolean accepted = "https".equalsIgnoreCase(uri.getScheme())
          || allowHttp && "http".equalsIgnoreCase(uri.getScheme());
      return accepted && host != null && hosts.contains(host.toLowerCase(Locale.ROOT)) && uri.getPath() != null
          ? uri.getPath()
          : null;
    } catch (IllegalArgumentException _) {
      return null;
    }
  }

  /** First group of the pattern in the text, null without a match. */
  static String group(Pattern pattern, String text) {
    Matcher matcher = pattern.matcher(text);
    return matcher.find() ? matcher.group(1) : null;
  }

  /** Downloads the file and refuses it above the configured size. */
  byte[] download(String url) throws Rejection, IOException, InterruptedException {
    return accept(IssuerDownload.get(url, maxBytes));
  }

  /** Posts a JSON query and refuses the answer above the configured size. */
  byte[] post(String url, String json) throws Rejection, IOException, InterruptedException {
    return accept(IssuerDownload.post(url, json, maxBytes));
  }

  static byte[] accept(IssuerDownload.Answer answer) throws Rejection {
    if (answer.tooLarge()) {
      throw new Rejection(SectorOutcome.INSUFFICIENT, "File too large");
    }
    if (answer.status() != 200) {
      throw new HttpRejection(answer.status());
    }
    return answer.body();
  }

  /** A failed request keeps its HTTP status, so a 401 or 403 can stop the source for the run. */
  static final class HttpRejection extends Rejection {
    private static final long serialVersionUID = 1L;
    private final int status;

    HttpRejection(int status) {
      super(SectorOutcome.TRANSIENT_FAILURE, "HTTP " + status);
      this.status = status;
    }

    @Override
    CompositionAnswer answer() {
      return SectorResponse.fundHttpFailure(status);
    }
  }

  /** True for an empty cell or a placeholder such as {@code -} or {@code N/A}. */
  static boolean missing(String value) {
    return value == null || MISSING.contains(value.strip());
  }

  /** Text of a cell, null for a placeholder. */
  static String optional(String value) {
    return missing(value) ? null : value.strip();
  }

  /**
   * A weight cell. A placeholder means the issuer published no weight, which leaves the list unusable; any other text
   * that is no number means the format changed.
   */
  static double weight(String value) throws Rejection {
    if (missing(value)) {
      throw new Rejection(SectorOutcome.INSUFFICIENT, "Missing weight");
    }
    String text = value.strip().replace(",", "");
    if (!DECIMAL.matcher(text).matches()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Weight is not a number");
    }
    double weight = Double.parseDouble(text);
    if (!Double.isFinite(weight)) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Weight is not a number");
    }
    return weight;
  }

  /** A complete issuer list of the whole fund. */
  static CompositionAnswer holdings(List<RawPosition> positions, WeightUnit unit, LocalDate asOf,
      Replication replication, SectorMatchMethod matchMethod) throws Rejection {
    if (positions.isEmpty()) {
      throw new Rejection(SectorOutcome.NOT_FOUND, "Empty holdings");
    }
    return new CompositionAnswer(SectorOutcome.VALID, new HoldingsContent(positions), unit, WeightBasis.WHOLE_FUND,
        true, asOf, null, replication, matchMethod, null, null, 200);
  }
}
