package grafioschtrader.connector.sector;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import grafioschtrader.connector.fundamental.FundamentalFeedSupport;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.WeightUnit;
import tools.jackson.databind.JsonNode;

/**
 * Reads the complete holdings of an Invesco UCITS fund from the product data of the EMEA website, addressed by the
 * fund ISIN. A first request for the share class details confirms that Invesco knows the ISIN and supplies the
 * replication method. The holdings carry name, ISIN and weight in percent, but neither an asset class nor a sector: a
 * row without an ISIN whose name mentions cash is cash, every other row of an equity fund counts as an equity and
 * every other row of any other fund stays an unmapped key.
 *
 * <p>
 * US funds are not covered. Their holdings identify a position by CUSIP and ticker only, without an exchange, and an
 * ISIN built from a CUSIP would carry the wrong country for a Canadian issuer.
 * </p>
 */
@Component
public class InvescoCompositionConnector extends IssuerCompositionConnector {
  private static final String BASE = "https://dng-api.invesco.com/cache/v1/accounts/en_GB/shareclasses/%s";
  private static final String DETAILS = BASE + "?expand=nav&idType=isin&variationType=fundDetails";
  private static final String HOLDINGS = BASE + "/holdings/fund?idType=isin";
  private static final Pattern ISIN_PATH = Pattern.compile("/([A-Za-z]{2}[A-Za-z0-9]{9}[0-9])(?=[-/_.]|$)");
  static final String CASH = "Cash";
  static final String EQUITY = "Equity";
  static final String OTHER = "Other";

  public InvescoCompositionConnector(SectorSources sources,
      @Value("${gt.sector.file.max.bytes:20971520}") long maxBytes) {
    super(sources, maxBytes);
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.INVESCO;
  }

  @Override
  protected Set<String> hosts() {
    return Set.of("www.invesco.com", "etf.invesco.com", "www.powersharesetf.com");
  }

  @Override
  protected String identifierInPath(String path) {
    String candidate = group(ISIN_PATH, path);
    return candidate == null ? null : validReference(candidate);
  }

  /** Only a UCITS fund, which the ISIN of a country other than the United States identifies. */
  @Override
  protected String validReference(String value) {
    String isin = EquityIdentifiers.validIsin(value);
    return isin == null || isin.startsWith("US") ? null : isin;
  }

  /**
   * Besides an issuer reference and an ISIN in the product link, a product link to an Invesco page whose path names no
   * ISIN suffices: the slug of such a page cannot be mapped to a fund, but the link proves the issuer, and the ISIN of
   * the security addresses the share class.
   */
  @Override
  Reference reference(Security fund, SecuritySectorConfig config) {
    Reference reference = super.reference(fund, config);
    if (reference != null || (config != null && config.getIssuerSource() != null)
        || linkPath(fund.getProductLink(), hosts()) == null) {
      return reference;
    }
    String isin = validReference(fund.getIsin());
    return isin == null ? null : new Reference(isin, SectorMatchMethod.ISIN);
  }

  @Override
  protected CompositionAnswer load(Security fund, Reference reference)
      throws Rejection, IOException, InterruptedException {
    String isin = reference.value();
    Replication replication = parseDetails(text(download(DETAILS.formatted(isin))), isin);
    Thread.sleep(PAUSE);
    boolean equityFund = fund.getAssetClass() != null
        && fund.getAssetClass().getCategoryType() == AssetclassType.EQUITIES;
    return parseHoldings(text(download(HOLDINGS.formatted(isin))), equityFund, replication, reference.method());
  }

  /**
   * @param body answer of the share class details request
   * @param isin requested fund ISIN, which the answer must repeat
   * @return PHYSICAL or SYNTHETIC for the documented replication methods, UNKNOWN otherwise
   * @throws Rejection when the answer is no JSON object or belongs to another share class
   */
  static Replication parseDetails(String body, String isin) throws Rejection {
    JsonNode root = object(body);
    String returned = FundamentalFeedSupport.text(root, "/isin");
    if (returned == null || !isin.equalsIgnoreCase(returned)) {
      throw new Rejection(SectorOutcome.NOT_FOUND, "Share class ISIN does not match");
    }
    String method = FundamentalFeedSupport.text(root, "/replicationMethod");
    String normalized = method == null ? "" : method.toLowerCase(Locale.ROOT);
    if (normalized.startsWith("physical")) {
      return Replication.PHYSICAL;
    }
    return normalized.startsWith("synthetic") || normalized.contains("swap") ? Replication.SYNTHETIC
        : Replication.UNKNOWN;
  }

  /**
   * @param body        answer of the holdings request
   * @param equityFund  whether the fund's asset class is equities, which makes every row with an ISIN an equity
   * @param replication replication method from the share class details
   * @param matchMethod how the fund ISIN was obtained
   * @return the complete holdings in percent with the effective date of the answer
   * @throws Rejection when the holdings array is missing or a weight is not published
   */
  static CompositionAnswer parseHoldings(String body, boolean equityFund, Replication replication,
      SectorMatchMethod matchMethod) throws Rejection {
    JsonNode root = object(body);
    JsonNode rows = root.path("holdings");
    if (!rows.isArray()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing holdings");
    }
    List<RawPosition> positions = new ArrayList<>(rows.size());
    for (JsonNode row : rows) {
      String isin = EquityIdentifiers.validIsin(FundamentalFeedSupport.text(row, "/isin"));
      String name = FundamentalFeedSupport.text(row, "/name");
      String type = isin != null ? (equityFund ? EQUITY : OTHER)
          : name != null && name.toLowerCase(Locale.ROOT).contains("cash") ? CASH : OTHER;
      positions.add(new RawPosition(isin, null, null, name, null, type, null,
          weight(FundamentalFeedSupport.text(row, "/weight"))));
    }
    return holdings(positions, WeightUnit.PERCENT, FundamentalFeedSupport.date(root, "/effectiveDate"), replication,
        matchMethod);
  }

  private static JsonNode object(String body) throws Rejection {
    JsonNode root = FundamentalFeedSupport.parse(body);
    if (root == null || !root.isObject()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Expected a JSON object");
    }
    return root;
  }

  private static String text(byte[] body) {
    return new String(body, StandardCharsets.UTF_8);
  }
}
