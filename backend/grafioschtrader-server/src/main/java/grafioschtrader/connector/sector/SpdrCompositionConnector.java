package grafioschtrader.connector.sector;

import java.io.IOException;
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

/**
 * Reads the daily holdings of a SPDR fund from the XLSX file of State Street. A fund listed in the United States is
 * addressed by its US ticker, any other fund by the ticker and Bloomberg exchange code of its European file, such as
 * {@code ZPRR-GY} from a product link ending in {@code -zprr-gy}. Neither file has an asset class column: a cash row is
 * recognised by its ticker or name, every other row of an equity fund counts as an equity and every other row of any
 * other fund stays an unmapped key. A CUSIP identifier and a ticker without an exchange give no listing key, so only a
 * row with an ISIN can be linked to an issue.
 */
@Component
public class SpdrCompositionConnector extends IssuerCompositionConnector {
  private static final String URL = "https://www.ssga.com/library-content/products/fund-data/etfs/us/"
      + "holdings-daily-us-en-%s.xlsx";
  private static final String EUROPEAN_URL = "https://www.ssga.com/library-content/products/fund-data/etfs/emea/"
      + "holdings-daily-emea-en-%s.xlsx";
  private static final Pattern TICKER_PATH = Pattern.compile("/etfs/(?:[a-z0-9]+-)+([a-z]{1,5})/?$",
      Pattern.CASE_INSENSITIVE);
  /** Ticker and exchange code at the end of a product link of State Street outside the United States. */
  private static final Pattern EUROPEAN_TICKER_PATH = Pattern
      .compile("/etfs/(?:[a-z0-9]+-)+([a-z0-9]{2,6}-[a-z]{2})/?$", Pattern.CASE_INSENSITIVE);
  private static final Pattern TICKER = Pattern.compile("[A-Z][A-Z0-9.-]{0,29}");
  private static final Pattern EUROPEAN_TICKER = Pattern.compile("([A-Z0-9]{2,6})[- ]([A-Z]{2})");
  private static final List<String> REQUIRED = List.of("Name", "Ticker", "Identifier", "Weight", "Sector");
  private static final List<String> EUROPEAN_REQUIRED = List.of("ISIN", "Security Name", "Percent of Fund");
  private static final String UNASSIGNED = "Unassigned";
  static final String CASH = "Cash";
  static final String EQUITY = "Equity";
  static final String OTHER = "Other";
  private final long maxUnzipped;
  private final int maxRows;

  public SpdrCompositionConnector(SectorSources sources, @Value("${gt.sector.file.max.bytes:20971520}") long maxBytes,
      @Value("${gt.sector.file.max.unzipped.bytes:104857600}") long maxUnzipped,
      @Value("${gt.sector.holdings.file.max.rows:5000}") int maxRows) {
    super(sources, maxBytes);
    this.maxUnzipped = maxUnzipped;
    this.maxRows = maxRows;
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.SPDR;
  }

  /**
   * A fund listed in the United States needs a US ticker, any other fund the ticker and exchange code of its European
   * file. A reference of the other region would request a file of another fund or none.
   */
  @Override
  public boolean supports(Security fund, SecuritySectorConfig config) {
    if (!super.supports(fund, config)) {
      return false;
    }
    return FundamentalFeedSupport.isUsListing(fund) != european(reference(fund, config).value());
  }

  private static boolean european(String reference) {
    return EUROPEAN_TICKER.matcher(reference).matches();
  }

  @Override
  protected Set<String> hosts() {
    return Set.of("www.ssga.com");
  }

  /** A path of the US site names the US ticker, a path of any other site ends with ticker and exchange code. */
  @Override
  protected String identifierInPath(String path) {
    String ticker = group(path.toLowerCase(Locale.ROOT).startsWith("/us/") ? TICKER_PATH : EUROPEAN_TICKER_PATH, path);
    return ticker == null ? null : ticker.toUpperCase(Locale.ROOT);
  }

  /** A US ticker such as {@code SPY}, or a European ticker with exchange code such as {@code ZPRR GY}. */
  @Override
  protected String validReference(String value) {
    String ticker = value.strip().toUpperCase(Locale.ROOT);
    var european = EUROPEAN_TICKER.matcher(ticker);
    if (european.matches()) {
      return european.group(1) + "-" + european.group(2);
    }
    return TICKER.matcher(ticker).matches() ? ticker : null;
  }

  @Override
  protected CompositionAnswer load(Security fund, Reference reference)
      throws Rejection, IOException, InterruptedException {
    String ticker = reference.value().toLowerCase(Locale.ROOT);
    boolean equityFund = fund.getAssetClass() != null
        && fund.getAssetClass().getCategoryType() == AssetclassType.EQUITIES;
    return european(reference.value())
        ? parseEuropean(download(EUROPEAN_URL.formatted(ticker)), maxUnzipped, maxRows, equityFund, reference.method())
        : parse(download(URL.formatted(ticker)), maxUnzipped, maxRows, equityFund, reference.method());
  }

  /**
   * @param xlsx        the downloaded workbook
   * @param maxUnzipped decompressed size limit
   * @param maxRows     row limit
   * @param equityFund  whether the fund's asset class is equities, which makes every non-cash row an equity
   * @param matchMethod how the ticker was obtained
   * @return the complete holdings in percent with the effective date of the {@code As of} cell
   * @throws Rejection when a limit is exceeded, the header is missing or a weight is not published
   */
  static CompositionAnswer parse(byte[] xlsx, long maxUnzipped, int maxRows, boolean equityFund,
      SectorMatchMethod matchMethod) throws Rejection {
    IssuerSheet sheet = IssuerSheet.locate(IssuerSheet.read(xlsx, maxUnzipped, maxRows), REQUIRED);
    int name = sheet.column("Name");
    int ticker = sheet.column("Ticker");
    int identifier = sheet.column("Identifier");
    int weight = sheet.column("Weight");
    int sector = sheet.column("Sector");
    List<RawPosition> positions = new ArrayList<>();
    for (List<String> row : sheet.dataRows()) {
      if (IssuerSheet.blank(row)) {
        if (!positions.isEmpty()) {
          // The disclaimer follows the list after an empty row.
          break;
        }
        continue;
      }
      String symbol = optional(IssuerSheet.cell(row, ticker));
      boolean cash = symbol != null && symbol.toUpperCase(Locale.ROOT).startsWith("CASH_");
      positions.add(new RawPosition(EquityIdentifiers.validIsin(IssuerSheet.cell(row, identifier)), null, symbol,
          optional(IssuerSheet.cell(row, name)), null, cash ? CASH : equityFund ? EQUITY : OTHER,
          cash ? null : optional(IssuerSheet.cell(row, sector)), weight(IssuerSheet.cell(row, weight)), null));
    }
    return holdings(positions, WeightUnit.PERCENT, sheet.asOfDate(), Replication.UNKNOWN, matchMethod);
  }

  /**
   * Reads the European file. Its weights add up to 100 without the currency balances and futures, which are listed with
   * the weight {@code -} and therefore skipped. A bond fund names its cash rows {@code Cash_EUR} and has no sector
   * column; the sector {@code Unassigned} is dropped.
   *
   * @param xlsx        the downloaded workbook
   * @param maxUnzipped decompressed size limit
   * @param maxRows     row limit
   * @param equityFund  whether the fund's asset class is equities, which makes every non-cash row an equity
   * @param matchMethod how the ticker was obtained
   * @return the holdings in percent with the date of the {@code Holdings As Of} cell
   * @throws Rejection when a limit is exceeded, the header is missing or no row has a weight
   */
  static CompositionAnswer parseEuropean(byte[] xlsx, long maxUnzipped, int maxRows, boolean equityFund,
      SectorMatchMethod matchMethod) throws Rejection {
    IssuerSheet sheet = IssuerSheet.locate(IssuerSheet.read(xlsx, maxUnzipped, maxRows), EUROPEAN_REQUIRED);
    int isin = sheet.column("ISIN");
    int name = sheet.column("Security Name");
    int weight = sheet.column("Percent of Fund");
    int sector = sheet.optionalColumn("Sector Classification");
    List<RawPosition> positions = new ArrayList<>();
    boolean rows = false;
    for (List<String> row : sheet.dataRows()) {
      if (IssuerSheet.blank(row)) {
        if (rows) {
          // The disclaimer follows the list after an empty row.
          break;
        }
        continue;
      }
      rows = true;
      String weightText = IssuerSheet.cell(row, weight);
      if (missing(weightText)) {
        continue;
      }
      String security = optional(IssuerSheet.cell(row, name));
      boolean cash = security != null && security.toUpperCase(Locale.ROOT).startsWith("CASH_");
      String sectorName = cash ? null : optional(IssuerSheet.cell(row, sector));
      positions.add(new RawPosition(EquityIdentifiers.validIsin(IssuerSheet.cell(row, isin)), null, null, security,
          null, cash ? CASH : equityFund ? EQUITY : OTHER, UNASSIGNED.equalsIgnoreCase(sectorName) ? null : sectorName,
          weight(weightText), null));
    }
    if (rows && positions.isEmpty()) {
      throw new Rejection(SectorOutcome.INSUFFICIENT, "Missing weight");
    }
    return holdings(positions, WeightUnit.PERCENT, sheet.asOfDate(), Replication.UNKNOWN, matchMethod);
  }
}
