package grafioschtrader.connector.sector;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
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
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MappingIterator;
import tools.jackson.dataformat.csv.CsvMapper;
import tools.jackson.dataformat.csv.CsvReadFeature;
import tools.jackson.dataformat.csv.CsvSchema;

/**
 * Looks up an L&G UCITS ETF by share class ISIN in the Swiss fund centre. The product page requires the financial
 * adviser audience selection. Only the document id is taken from its downloads, so every request stays on the fund
 * centre host. The basket supplies weights as fractions and leaves cash as the uncovered remainder. Commodity funds
 * instead publish index weights directly on the product page, including synthetic funds with collateral baskets.
 */
@Component
public class LandgCompositionConnector extends IssuerCompositionConnector {
  private static final String BASE = "https://fundcentres.landg.com";
  private static final String FUNDS = BASE + "/srp/api/fund-centre/48?audience=312&language=1";
  private static final String AUDIENCE = "srpperm=1; srpperm-multiaudience-UT-adviser-JR-CH=1";
  private static final Set<String> HOSTS = Set.of("fundcentres.landg.com", "fundcentres.lgim.com", "am.landg.com",
      "www.lgim.com");
  private static final Pattern PRODUCT_PATH = Pattern.compile("/en/ch/adviser-wealth/[-A-Za-z0-9_&/]+");
  private static final Pattern STATIC_DATA = Pattern
      .compile("<script\\b[^>]{0,512}\\sid=[\"']static-data[\"'][^>]{0,512}>");
  private static final Pattern DOCUMENT = Pattern.compile("/srp/documents-id/([0-9a-f-]{36})/Fundholdings\\.csv$");
  private static final String EQUITY = "Equity";
  private static final String OTHER = "Other";
  private static final String HEADER = "Security Description,ISIN,Trading Currency,Constituent Weight (Base)";
  private static final Pattern TRADE_DATE = Pattern.compile("(?m)^Basket Trade Date(\\d{4}-\\d{2}-\\d{2})$");
  private static final Pattern RECORD_COUNT = Pattern.compile("(?m)^Record Count(\\d+)$");
  private static final CsvMapper CSV = CsvMapper.builder().enable(CsvReadFeature.WRAP_AS_ARRAY).build();

  @Value("${gt.sector.holdings.file.max.rows:5000}")
  private int maxRows;

  private Map<String, ShareClass> funds = Map.of();
  private Instant expires = Instant.MIN;

  public LandgCompositionConnector(SectorSources sources,
      @Value("${gt.sector.file.max.bytes:20971520}") long maxBytes) {
    super(sources, maxBytes);
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.LANDG;
  }

  @Override
  public List<String> getDatasets() {
    return List.of("holdings", "commodity");
  }

  @Override
  protected Set<String> hosts() {
    return HOSTS;
  }

  @Override
  protected String identifierInPath(String path) {
    return nonUsIsinInPath(path);
  }

  @Override
  protected String validReference(String value) {
    return nonUsIsin(value);
  }

  @Override
  Reference reference(Security fund, SecuritySectorConfig config) {
    return referenceByIsin(fund, config);
  }

  /** The fund page is shared by all classes, but each has its own list of downloads. */
  record ShareClass(String path, String id, boolean equity) {
  }

  record Product(String documentId, Replication replication) {
  }

  @Override
  protected CompositionAnswer load(Security fund, Reference reference)
      throws Rejection, IOException, InterruptedException {
    ShareClass share = shareClass(reference.value());
    String html = new String(request(BASE + share.path(), AUDIENCE), StandardCharsets.UTF_8);
    if (IFundCompositionConnector.isCommodity(fund)) {
      return parseCommodity(html, share.id(), reference.method());
    }
    Product product = product(html, share.id());
    if (product.replication() == Replication.SYNTHETIC) {
      // All Commodities publishes a different portfolio file with synthetic exposures. Keep the issuer's evidence
      // for the proxy decision without treating that file as an equity basket.
      return new CompositionAnswer(SectorOutcome.INSUFFICIENT, null, null, null, false, null, null,
          Replication.SYNTHETIC, reference.method(), null, "Synthetic fund", 200);
    }
    byte[] csv = request(BASE + "/srp/documents-id/" + product.documentId() + "/Fundholdings.csv", null);
    return parse(csv, maxRows, share.equity(), product.replication(), reference.method());
  }

  private byte[] request(String url, String cookie) throws IOException, InterruptedException, Rejection {
    IssuerDownload.Answer answer = IssuerDownload.get(url, cookie, maxBytes);
    Thread.sleep(PAUSE);
    return accept(answer);
  }

  private synchronized ShareClass shareClass(String isin) throws IOException, InterruptedException, Rejection {
    if (!Instant.now().isBefore(expires)) {
      funds = fundList(new String(request(FUNDS, null), StandardCharsets.UTF_8));
      expires = Instant.now().plus(Duration.ofHours(1));
    }
    ShareClass share = funds.get(isin);
    if (share == null) {
      throw new Rejection(SectorOutcome.NOT_FOUND, "No L&G share class for the ISIN");
    }
    if (!PRODUCT_PATH.matcher(share.path()).matches() || share.id().isBlank()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Invalid L&G fund page or share class id");
    }
    return share;
  }

  /** Resolves the fields of the positional arrays once per catalogue, without retaining unrelated product data. */
  static Map<String, ShareClass> fundList(String body) throws Rejection {
    JsonNode root = FundamentalFeedSupport.parse(body);
    if (root == null || !root.path("funds").isArray()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing L&G fund list");
    }
    JsonNode metadata = root.path("metadata");
    int url = column(metadata.path("fund_fields"), "fundPageURL");
    int asset = column(metadata.path("fund_fields"), "assetClass");
    int isin = column(metadata.path("share_class_fields"), "shareclassISIN");
    Map<String, ShareClass> result = new HashMap<>();
    for (JsonNode fund : root.path("funds")) {
      String path = fund.path("data").path(url).asString("");
      boolean equity = EQUITY.equals(fund.path("data").path(asset).asString(""));
      for (JsonNode share : fund.path("share_classes")) {
        String key = EquityIdentifiers.validIsin(share.path("data").path(isin).asString(null));
        if (key != null) {
          result.put(key, new ShareClass(path, share.path("id").asString(""), equity));
        }
      }
    }
    return result;
  }

  private static int column(JsonNode fields, String name) throws Rejection {
    for (int i = 0; i < fields.size(); i++) {
      if (name.equals(fields.path(i).path("code_name").asString(""))) {
        return i;
      }
    }
    throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing L&G field " + name);
  }

  private static JsonNode sections(String html) throws Rejection {
    Matcher script = STATIC_DATA.matcher(html);
    int end = script.find() ? html.indexOf("</script>", script.end()) : -1;
    JsonNode data = end < 0 ? null : FundamentalFeedSupport.parse(html.substring(script.end(), end));
    if (data == null || !data.path("pageSections").isArray()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing or invalid L&G static-data");
    }
    return data.path("pageSections");
  }

  /** Finds the requested class's document and the replication method regardless of the order of page sections. */
  static Product product(String html, String shareClassId) throws Rejection {
    JsonNode sections = sections(html);
    for (JsonNode section : sections) {
      for (JsonNode entry : section.at("/canvas/part/downloads/part/data").path(shareClassId)) {
        String id = group(DOCUMENT, entry.path("url").asString(""));
        if (id != null) {
          return new Product(id, replication(sections, shareClassId));
        }
      }
    }
    throw new Rejection(SectorOutcome.NOT_FOUND, "No holdings link for the L&G share class");
  }

  private static Replication replication(JsonNode sections, String shareClassId) {
    Replication replication = Replication.UNKNOWN;
    for (JsonNode section : sections) {
      JsonNode method = section.at("/canvas/part/fundFacts/part/replicationMethod/part/data");
      if (method.isObject()) {
        method = method.path(shareClassId);
      }
      for (JsonNode row : method) {
        String value = row.path(1).asString("").toLowerCase(Locale.ROOT);
        if (value.startsWith("synthetic") || value.contains("swap")) {
          replication = Replication.SYNTHETIC;
        } else if (value.startsWith("physical") && replication == Replication.UNKNOWN) {
          replication = Replication.PHYSICAL;
        }
      }
    }
    return replication;
  }

  /** The same sector table can occur on multiple tabs. Only one copy belongs to the index. */
  static CompositionAnswer parseCommodity(String html, String shareClassId, SectorMatchMethod method) throws Rejection {
    JsonNode sections = sections(html);
    Replication replication = replication(sections, shareClassId);
    JsonNode groups = table(sections, "/part/sector");
    if (groups == null || !groups.path("data").isArray()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing L&G sector table");
    }
    if (groups.path("data").isEmpty()) {
      return new CompositionAnswer(SectorOutcome.INSUFFICIENT, null, null, null, false, null, null, replication, method,
          null, "Empty L&G sector table", 200);
    }
    LocalDate asOf = FundamentalFeedSupport.date(groups, "/asAtDate");
    if (asOf == null) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Invalid L&G sector date");
    }
    JsonNode types = table(sections, "/part/top10Holdings/part/list");
    if (types == null || types.path("data").isEmpty()) {
      types = table(sections, "/part/commodity");
    }
    List<RawCommodityWeight> details = types != null && asOf.equals(FundamentalFeedSupport.date(types, "/asAtDate"))
        ? weights(types, true)
        : List.of();
    var content = new CommodityContent(CommodityPayloadKind.GROUP_AND_TOP_TYPES, weights(groups, false), details,
        List.of());
    return new CompositionAnswer(SectorOutcome.VALID, content, WeightUnit.PERCENT, WeightBasis.WHOLE_FUND, true, asOf,
        null, replication, method, null, null, 200);
  }

  /** Returns the first populated table, retaining an empty one to distinguish no data from a changed layout. */
  private static JsonNode table(JsonNode sections, String path) {
    JsonNode empty = null;
    for (JsonNode section : sections) {
      for (JsonNode tab : section.at("/canvas/part/tabs/part")) {
        JsonNode node = tab.at(path);
        if (!node.isMissingNode()) {
          empty = node.path("part");
          if (empty.path("data").isArray() && !empty.path("data").isEmpty()) {
            return empty;
          }
        }
      }
    }
    return empty;
  }

  private static List<RawCommodityWeight> weights(JsonNode table, boolean skipOther) throws Rejection {
    List<RawCommodityWeight> result = new ArrayList<>();
    for (JsonNode row : table.path("data")) {
      String name = row.path(0).asString("");
      if (name.isBlank() || !row.isArray() || row.size() < 2) {
        throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Invalid L&G commodity row");
      }
      if (!skipOther || !OTHER.equalsIgnoreCase(name.strip())) {
        result.add(new RawCommodityWeight(name, weight(row.path(1).asString(null))));
      }
    }
    return result;
  }

  /**
   * @param csv         complete basket file, including the disclaimer and record count
   * @param maxRows     limit on constituent rows
   * @param equityFund  whether the fund centre classifies the fund as Equity
   * @param replication evidence from the product page
   * @param matchMethod how the share class ISIN was obtained
   * @return published fractions at the basket trade date
   * @throws Rejection for a changed layout or count, an oversized basket or a missing weight
   */
  static CompositionAnswer parse(byte[] csv, int maxRows, boolean equityFund, Replication replication,
      SectorMatchMethod matchMethod) throws Rejection {
    String text = new String(csv, StandardCharsets.UTF_8).replace("\r\n", "\n");
    int header = text.indexOf("\n" + HEADER + "\n");
    if (header < 0) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing L&G holdings header");
    }
    String date = group(TRADE_DATE, text.substring(0, header));
    int start = header + HEADER.length() + 2;
    int end = text.indexOf("\n\n", start - 1);
    if (date == null || end < 0) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing basket date or end of holdings");
    }
    List<RawPosition> positions = new ArrayList<>();
    try (MappingIterator<String[]> rows = CSV.readerFor(String[].class).with(CsvSchema.emptySchema())
        .readValues(text.substring(start, end + 1))) {
      LocalDate asOf = LocalDate.parse(date);
      while (rows.hasNextValue()) {
        if (positions.size() >= maxRows) {
          throw new Rejection(SectorOutcome.INSUFFICIENT, "Too many L&G holdings");
        }
        String[] row = rows.nextValue();
        if (row.length != 4) {
          throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Unexpected L&G holdings columns");
        }
        positions.add(new RawPosition(EquityIdentifiers.validIsin(row[1]), null, null, optional(row[0]), null,
            equityFund ? EQUITY : OTHER, null, weight(row[3]), null));
      }
      if (!Integer.toString(positions.size()).equals(group(RECORD_COUNT, text.substring(end)))) {
        throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "L&G record count mismatch");
      }
      return holdings(positions, WeightUnit.FRACTION, asOf, replication, matchMethod);
    } catch (JacksonException | DateTimeParseException _) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Invalid L&G holdings or trade date");
    }
  }
}
