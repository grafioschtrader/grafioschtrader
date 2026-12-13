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
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.WeightUnit;
import tools.jackson.databind.JsonNode;

/**
 * Reads the complete holdings of a VanEck fund from the content blocks of the VanEck website, addressed by the
 * VanEck fund ticker. That ticker is not unique across domiciles: the US fund SMH and the Irish UCITS fund UCTSMH share
 * the trading symbol SMH. Neither answer names the fund ISIN, so a first request for the fund details checks that the
 * domicile matches the country of the security's ISIN, and supplies the product structure as evidence of the
 * replication method. A ticker taken from a product link of an Irish fund is tried with the prefix {@code UCT} as
 * well.
 */
@Component
public class VanEckCompositionConnector extends IssuerCompositionConnector {
  private static final String DETAILS = "https://www.vaneck.com/Main/FundDetailsBlock/GetContent/"
      + "?blockId=397109&pageId=233169&ticker=%s&epslanguage=de-CH";
  private static final String HOLDINGS = "https://www.vaneck.com/Main/HoldingsBlock/GetDataset/"
      + "?blockId=194738&pageId=233169&ticker=%s&epslanguage=de-CH";
  private static final Pattern SHORT_PATH = Pattern.compile("^/[a-z]{2}/[a-z]{2}/([a-z0-9]{2,10})/?$",
      Pattern.CASE_INSENSITIVE);
  private static final Pattern LONG_PATH = Pattern.compile(
      "/exchange-traded-funds/[a-z0-9-]+/([a-z0-9]{2,10})-[a-z0-9-]+/?$", Pattern.CASE_INSENSITIVE);
  private static final Pattern TICKER = Pattern.compile("[A-Z][A-Z0-9]{0,29}");
  static final String UCITS_PREFIX = "UCT";

  public VanEckCompositionConnector(SectorSources sources,
      @Value("${gt.sector.file.max.bytes:20971520}") long maxBytes) {
    super(sources, maxBytes);
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.VANECK;
  }

  /** The domicile check needs the ISIN of the security. */
  @Override
  public boolean supports(Security fund, SecuritySectorConfig config) {
    return EquityIdentifiers.validIsin(fund.getIsin()) != null && super.supports(fund, config);
  }

  @Override
  protected Set<String> hosts() {
    return Set.of("www.vaneck.com");
  }

  @Override
  protected String identifierInPath(String path) {
    String ticker = group(SHORT_PATH, path);
    if (ticker == null) {
      ticker = group(LONG_PATH, path);
    }
    return ticker == null ? null : validReference(ticker);
  }

  @Override
  protected String validReference(String value) {
    String ticker = value.strip().toUpperCase(Locale.ROOT);
    return TICKER.matcher(ticker).matches() ? ticker : null;
  }

  @Override
  protected CompositionAnswer load(Security fund, Reference reference)
      throws Rejection, IOException, InterruptedException {
    String isin = EquityIdentifiers.validIsin(fund.getIsin());
    for (String ticker : candidates(reference, isin)) {
      Replication replication;
      try {
        replication = parseDetails(text(download(DETAILS.formatted(ticker))), ticker, isin);
      } catch (Rejection e) {
        if (e.answer().outcome() == SectorOutcome.NOT_FOUND) {
          Thread.sleep(PAUSE);
          continue;
        }
        throw e;
      }
      Thread.sleep(PAUSE);
      return parseHoldings(text(download(HOLDINGS.formatted(ticker))), ticker, replication, reference.method());
    }
    throw new Rejection(SectorOutcome.NOT_FOUND,
        "No VanEck fund with this ticker is domiciled in " + isin.substring(0, 2));
  }

  /**
   * @param reference ticker from the issuer reference or the product link
   * @param isin      ISIN of the security
   * @return the ticker, followed by its UCITS variant for an Irish fund whose ticker came from a product link
   */
  static List<String> candidates(Reference reference, String isin) {
    String ticker = reference.value();
    return reference.method() == SectorMatchMethod.PRODUCT_LINK && isin.startsWith("IE")
        && !ticker.startsWith(UCITS_PREFIX) ? List.of(ticker, UCITS_PREFIX + ticker) : List.of(ticker);
  }

  /**
   * @param body   answer of the fund details request
   * @param ticker requested VanEck fund ticker, which the answer must repeat
   * @param isin   ISIN of the security, whose country must be the fund's domicile
   * @return PHYSICAL or SYNTHETIC for the documented product structures, UNKNOWN otherwise
   * @throws Rejection NOT_FOUND when the ticker is unknown or the fund has another domicile, STRUCTURE_CHANGED when the
   *                   answer has an unexpected shape
   */
  static Replication parseDetails(String body, String ticker, String isin) throws Rejection {
    JsonNode data = object(body).path("data");
    JsonNode values = data.path("Values");
    if (!values.isArray()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing fund details");
    }
    if (!ticker.equalsIgnoreCase(FundamentalFeedSupport.text(data, "/Ticker"))) {
      throw new Rejection(SectorOutcome.NOT_FOUND, "Fund ticker does not match");
    }
    String domicile = null;
    String structure = null;
    for (JsonNode value : values) {
      String title = FundamentalFeedSupport.text(value, "/Title");
      if ("Domicile".equals(title)) {
        domicile = FundamentalFeedSupport.text(value, "/Value");
      } else if ("Product Structure".equals(title)) {
        structure = FundamentalFeedSupport.text(value, "/Value");
      }
    }
    String country = domicileCountry(domicile);
    if (country == null || !isin.startsWith(country)) {
      throw new Rejection(SectorOutcome.NOT_FOUND, "Fund domicile " + domicile + " does not match the ISIN");
    }
    String normalized = structure == null ? "" : structure.toLowerCase(Locale.ROOT);
    if (normalized.startsWith("physical")) {
      return Replication.PHYSICAL;
    }
    return normalized.startsWith("synthetic") || normalized.contains("swap") ? Replication.SYNTHETIC
        : Replication.UNKNOWN;
  }

  /**
   * @param domicile English country name of the fund details, such as {@code The Netherlands} or {@code USA}
   * @return ISO alpha-2 code, null when the name is unknown or published as a placeholder
   */
  static String domicileCountry(String domicile) {
    if (missing(domicile)) {
      return null;
    }
    String name = domicile.strip();
    if (name.startsWith("The ")) {
      name = name.substring(4);
    }
    return switch (name) {
    case "USA", "U.S.", "United States" -> "US";
    default -> EquityIdentifiers.countryCode(name);
    };
  }

  /**
   * @param body        answer of the holdings request
   * @param ticker      requested VanEck fund ticker, which every row must repeat
   * @param replication replication method from the fund details
   * @param matchMethod how the ticker was obtained
   * @return the complete holdings in percent with the effective date of the answer
   * @throws Rejection when the holdings are missing, belong to another fund or a weight is not published
   */
  static CompositionAnswer parseHoldings(String body, String ticker, Replication replication,
      SectorMatchMethod matchMethod) throws Rejection {
    JsonNode root = object(body);
    JsonNode rows = root.path("Holdings");
    if (!rows.isArray()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing holdings");
    }
    List<RawPosition> positions = new ArrayList<>(rows.size());
    for (JsonNode row : rows) {
      if (!ticker.equalsIgnoreCase(FundamentalFeedSupport.text(row, "/Ticker"))) {
        throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Holding of another fund");
      }
      String label = FundamentalFeedSupport.text(row, "/Label");
      String symbol = label == null || label.startsWith("-") ? null : label.split("\\s+")[0];
      positions.add(new RawPosition(EquityIdentifiers.validIsin(FundamentalFeedSupport.text(row, "/ISIN")), null,
          optional(symbol), FundamentalFeedSupport.text(row, "/HoldingName"),
          EquityIdentifiers.countryCode(FundamentalFeedSupport.text(row, "/Country")),
          FundamentalFeedSupport.text(row, "/AssetClass"), FundamentalFeedSupport.text(row, "/Sector"),
          weight(FundamentalFeedSupport.text(row, "/Weight"))));
    }
    return holdings(positions, WeightUnit.PERCENT, FundamentalFeedSupport.date(root, "/AsOfDate"), replication,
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
