package grafioschtrader.connector.sector;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import grafioschtrader.connector.fundamental.FundamentalFeedSupport;
import grafioschtrader.entities.Security;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.WeightUnit;
import tools.jackson.databind.JsonNode;

/**
 * Reads the complete holdings of an iShares fund from the Swiss product data of BlackRock, addressed by the product id.
 * The query uses the institutional audience so funds restricted to professional clients in Switzerland are also
 * returned. A second request for the key fund facts supplies the product structure, which is evidence of the
 * replication method.
 */
@Component
public class IsharesCompositionConnector extends IssuerCompositionConnector {
  private static final String URL = "https://www.blackrock.com/varnish-api/uk-retail01-product-data/product-data/"
      + "api/v2/get-product-data?appType=PRODUCT_PAGE&appSubType=ISHARES&targetSite=ishares-ch&locale=en_CH"
      + "&portfolioId=%s&component=%s&userType=institutional";
  private static final Pattern PRODUCT_PATH = Pattern
      .compile("/(?:produ(?:kte|cts|its|ctos|cten|kter|tos)|prodotti|tuotteet)/(\\d+)(?:/|$)");
  private static final Pattern PRODUCT_ID = Pattern.compile("[0-9]{1,80}");
  private static final Pattern CURRENCY_CODE = Pattern.compile("[A-Z]{3}");
  private static final String HOLDINGS_POINTS = "/componentsByNameMap/holdings/containersByNameMap/all/"
      + "dataPointsByNameMap";
  private static final String STRUCTURE = "/componentsByNameMap/keyFundFacts/containersByNameMap/default/"
      + "dataPointsByNameMap/productStructure/value";
  /** Only holdingPercent, assetClass and sectorName are required; identifiers and metadata columns may be absent. */
  private static final List<String> COLUMNS = List.of("holdingPercent", "isin", "exchange", "ticker", "assetClass",
      "sectorName", "countryOfRisk", "issueName", "marketCurrencyCode");
  private static final Set<Integer> OPTIONAL_COLUMNS = Set.of(1, 2, 3, 6, 7, 8);

  public IsharesCompositionConnector(SectorSources sources,
      @Value("${gt.sector.file.max.bytes:20971520}") long maxBytes) {
    super(sources, maxBytes);
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.ISHARES;
  }

  @Override
  protected Set<String> hosts() {
    return Set.of("www.ishares.com", "www.blackrock.com");
  }

  @Override
  protected String identifierInPath(String path) {
    return group(PRODUCT_PATH, path);
  }

  @Override
  protected String validReference(String value) {
    String id = value.strip();
    return PRODUCT_ID.matcher(id).matches() ? id : null;
  }

  @Override
  protected CompositionAnswer load(Security fund, Reference reference)
      throws Rejection, IOException, InterruptedException {
    String holdings = new String(download(URL.formatted(reference.value(), "holdings")), StandardCharsets.UTF_8);
    CompositionAnswer answer = parseHoldings(holdings, reference.value(), reference.method());
    Thread.sleep(PAUSE);
    Replication replication;
    try {
      replication = parseStructure(
          new String(download(URL.formatted(reference.value(), "keyFundFacts")), StandardCharsets.UTF_8),
          reference.value());
    } catch (Rejection _) {
      // The holdings remain usable without evidence of the replication method.
      replication = Replication.UNKNOWN;
    }
    return new CompositionAnswer(answer.outcome(), answer.content(), answer.unit(), answer.basis(), answer.complete(),
        answer.asOfDate(), answer.publishedDate(), replication, answer.matchMethod(), answer.sourceVersion(),
        answer.reason(), answer.httpStatus());
  }

  /**
   * Zips the parallel arrays of the holdings component by row.
   *
   * @param body        answer of the holdings request
   * @param productId   requested product id, which the answer must repeat
   * @param matchMethod how the product id was obtained
   * @return the complete holdings in percent
   * @throws Rejection when the answer belongs to another product, lacks a column or has columns of unequal length
   */
  static CompositionAnswer parseHoldings(String body, String productId, SectorMatchMethod matchMethod)
      throws Rejection {
    JsonNode root = product(body, productId);
    JsonNode points = root.at(HOLDINGS_POINTS);
    if (!points.isObject()) {
      throw new Rejection(SectorOutcome.NOT_FOUND, "No holdings component");
    }
    List<JsonNode> columns = new ArrayList<>();
    for (String name : COLUMNS) {
      columns.add(points.path(name).path("value"));
    }
    JsonNode weights = columns.getFirst();
    if (!weights.isArray()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing holdingPercent");
    }
    int rows = weights.size();
    for (int c = 1; c < columns.size(); c++) {
      JsonNode column = columns.get(c);
      if (column.isMissingNode()) {
        if (OPTIONAL_COLUMNS.contains(c)) {
          continue;
        }
        throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing column " + COLUMNS.get(c));
      }
      // A present column must cover every row.
      if (!column.isArray() || column.size() != rows) {
        throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Unequal column " + COLUMNS.get(c));
      }
    }
    List<RawPosition> positions = new ArrayList<>(rows);
    for (int r = 0; r < rows; r++) {
      positions.add(new RawPosition(EquityIdentifiers.validIsin(cell(columns.get(1), r)), cell(columns.get(2), r),
          cell(columns.get(3), r), cell(columns.get(7), r), cell(columns.get(6), r), cell(columns.get(4), r),
          cell(columns.get(5), r), weight(cell(columns.getFirst(), r)), currency(cell(columns.get(8), r))));
    }
    return holdings(positions, WeightUnit.PERCENT, asOf(points), Replication.UNKNOWN, matchMethod);
  }

  private static String currency(String value) {
    if (value == null) {
      return null;
    }
    String code = value.strip().toUpperCase(Locale.ROOT);
    return CURRENCY_CODE.matcher(code).matches() ? code : null;
  }

  /**
   * @param body      answer of the key fund facts request
   * @param productId requested product id
   * @return PHYSICAL or SYNTHETIC for the documented product structures, UNKNOWN otherwise
   */
  static Replication parseStructure(String body, String productId) throws Rejection {
    String structure = FundamentalFeedSupport.text(product(body, productId), STRUCTURE);
    return switch (structure == null ? "" : structure) {
    case "Physical" -> Replication.PHYSICAL;
    case "Synthetic" -> Replication.SYNTHETIC;
    default -> Replication.UNKNOWN;
    };
  }

  private static JsonNode product(String body, String productId) throws Rejection {
    JsonNode root = FundamentalFeedSupport.parse(body);
    if (root == null || !root.isObject()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Expected a JSON object");
    }
    JsonNode returned = root.findValue("productId");
    if (returned == null || !productId.equals(returned.asString("").strip())) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Product id does not match");
    }
    return root;
  }

  private static LocalDate asOf(JsonNode points) {
    String value = FundamentalFeedSupport.text(points, "/asOfDate/value");
    try {
      return value == null ? null : LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE);
    } catch (DateTimeParseException _) {
      return null;
    }
  }

  /** Text of a row in a column; an element may be a scalar or an object carrying its own value. */
  private static String cell(JsonNode column, int row) {
    if (column.isMissingNode()) {
      return null;
    }
    JsonNode node = column.get(row);
    if (node != null && node.isObject()) {
      node = node.path("value");
    }
    if (node == null || node.isMissingNode() || node.isNull()) {
      return null;
    }
    return optional(node.asString(""));
  }
}
