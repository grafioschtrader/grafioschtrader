package grafioschtrader.connector.sector;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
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
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.WeightUnit;
import tools.jackson.databind.JsonNode;

/**
 * Reads the complete holdings of an Amundi fund, including the former Lyxor funds, from the product data service of
 * the Amundi ETF website, addressed by the fund ISIN. One query returns the share class with its replication
 * methodology and the composition with ISIN, instrument type, GICS sector and weight as a fraction. A swap-based fund
 * lists its substitute basket, which the replication rule keeps out of the published composition.
 *
 * <p>
 * The website asks a visitor for an investor profile before it shows product data; the query states the profile of a
 * professional investor in Switzerland, as the product pages for professionals do.
 * </p>
 */
@Component
public class AmundiCompositionConnector extends IssuerCompositionConnector {
  private static final String URL = "https://www.amundietf.ch/mapi/ProductAPI/getProductsData";
  private static final String QUERY = """
      {"context":{"countryCode":"CHE","languageCode":"en","userProfileName":"INSTIT"},"productIds":["%s"],\
      "productType":"PRODUCT","characteristics":["ISIN","FUND_REPLICATION_METHODOLOGY"],\
      "composition":{"compositionFields":["date","type","isin","name","weight","sector",\
      "countryOfRisk"]}}""";
  private static final Pattern ISIN_PATH = Pattern.compile("/([A-Za-z]{2}[A-Za-z0-9]{9}[0-9])(?=[-/_.]|$)");
  private static final Set<String> HOSTS = Set.of("www.amundietf.ch", "www.amundietf.de", "www.amundietf.com",
      "www.amundietf.fr", "www.amundietf.it", "www.amundietf.es", "www.amundietf.at", "www.amundietf.nl",
      "www.amundietf.co.uk", "www.lyxoretf.ch", "www.lyxoretf.de", "www.lyxoretf.com", "www.lyxoretf.fr");

  public AmundiCompositionConnector(SectorSources sources,
      @Value("${gt.sector.file.max.bytes:20971520}") long maxBytes) {
    super(sources, maxBytes);
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.AMUNDI;
  }

  @Override
  protected Set<String> hosts() {
    return HOSTS;
  }

  @Override
  protected String identifierInPath(String path) {
    String candidate = group(ISIN_PATH, path);
    return candidate == null ? null : validReference(candidate);
  }

  /** Amundi funds are domiciled in Europe; an ISIN of the United States is never one of them. */
  @Override
  protected String validReference(String value) {
    String isin = EquityIdentifiers.validIsin(value);
    return isin == null || isin.startsWith("US") ? null : isin;
  }

  /**
   * Besides an issuer reference and an ISIN in an HTTPS product link, a link to an Amundi or Lyxor page whose path names
   * no ISIN suffices, even an old HTTP link: the link is never requested, it only proves the issuer, and the ISIN of
   * the security addresses the fund.
   */
  @Override
  Reference reference(Security fund, SecuritySectorConfig config) {
    Reference reference = super.reference(fund, config);
    if (reference != null || (config != null && config.getIssuerSource() != null)
        || !issuerLink(fund.getProductLink())) {
      return reference;
    }
    String isin = validReference(fund.getIsin());
    return isin == null ? null : new Reference(isin, SectorMatchMethod.ISIN);
  }

  /**
   * @param link product link of the security
   * @return whether the link points to an Amundi or Lyxor ETF website over HTTP or HTTPS
   */
  static boolean issuerLink(String link) {
    if (link == null || link.isBlank()) {
      return false;
    }
    try {
      URI uri = URI.create(link.strip());
      String scheme = uri.getScheme();
      return uri.getHost() != null && ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
          && HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT));
    } catch (IllegalArgumentException _) {
      return false;
    }
  }

  @Override
  protected CompositionAnswer load(Security fund, Reference reference)
      throws Rejection, IOException, InterruptedException {
    String isin = reference.value();
    return parse(new String(post(URL, QUERY.formatted(isin)), StandardCharsets.UTF_8), isin, reference.method());
  }

  /**
   * @param body        answer of the product data query
   * @param isin        requested fund ISIN, which the answer must repeat
   * @param matchMethod how the fund ISIN was obtained
   * @return the complete holdings as fractions, with the replication methodology of the share class
   * @throws Rejection NOT_FOUND when the answer has no product for the ISIN, STRUCTURE_CHANGED when the composition is
   *                   missing, INSUFFICIENT when a weight is not published
   */
  static CompositionAnswer parse(String body, String isin, SectorMatchMethod matchMethod) throws Rejection {
    JsonNode root = FundamentalFeedSupport.parse(body);
    if (root == null || !root.isObject()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Expected a JSON object");
    }
    JsonNode product = root.path("products").path(0);
    if (!isin.equalsIgnoreCase(FundamentalFeedSupport.text(product, "/productId"))) {
      throw new Rejection(SectorOutcome.NOT_FOUND, "No product for the ISIN");
    }
    JsonNode rows = product.path("composition").path("compositionData");
    if (!rows.isArray()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing composition");
    }
    List<RawPosition> positions = new ArrayList<>(rows.size());
    LocalDate asOf = null;
    for (JsonNode row : rows) {
      JsonNode cells = row.path("compositionCharacteristics");
      LocalDate date = FundamentalFeedSupport.date(cells, "/date");
      if (date != null && (asOf == null || date.isAfter(asOf))) {
        asOf = date;
      }
      positions.add(new RawPosition(EquityIdentifiers.validIsin(FundamentalFeedSupport.text(cells, "/isin")), null,
          null, FundamentalFeedSupport.text(cells, "/name"), FundamentalFeedSupport.text(cells, "/countryOfRisk"),
          FundamentalFeedSupport.text(cells, "/type"),
          FundamentalFeedSupport.text(cells, "/sector"), weight(FundamentalFeedSupport.text(row, "/weight"))));
    }
    return holdings(positions, WeightUnit.FRACTION, asOf,
        replication(FundamentalFeedSupport.text(product, "/characteristics/FUND_REPLICATION_METHODOLOGY")),
        matchMethod);
  }

  /**
   * @param methodology published value such as {@code Direct(Physical)} or {@code Indirect(Swap Based)}
   * @return PHYSICAL for a direct, SYNTHETIC for an indirect or swap-based fund, UNKNOWN otherwise
   */
  static Replication replication(String methodology) {
    String normalized = methodology == null ? "" : methodology.toLowerCase(Locale.ROOT);
    if (normalized.startsWith("indirect") || normalized.contains("swap")) {
      return Replication.SYNTHETIC;
    }
    return normalized.startsWith("direct") || normalized.contains("physical") ? Replication.PHYSICAL
        : Replication.UNKNOWN;
  }
}
