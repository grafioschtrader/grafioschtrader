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
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.WeightUnit;

/**
 * Reads the daily holdings of a US SPDR fund from the XLSX file of State Street, addressed by the US ticker. The file
 * has no asset class column: a cash row is recognised by its ticker, every other row of an equity fund counts as an
 * equity and every other row of any other fund stays an unmapped key. A CUSIP identifier and a ticker without an
 * exchange give no listing key, so only a row with an ISIN can be linked to an issue.
 */
@Component
public class SpdrCompositionConnector extends IssuerCompositionConnector {
  private static final String URL = "https://www.ssga.com/library-content/products/fund-data/etfs/us/"
      + "holdings-daily-us-en-%s.xlsx";
  private static final Pattern TICKER_PATH = Pattern.compile("/etfs/(?:[a-z0-9]+-)+([a-z]{1,5})/?$",
      Pattern.CASE_INSENSITIVE);
  private static final Pattern TICKER = Pattern.compile("[A-Z][A-Z0-9.-]{0,29}");
  private static final List<String> REQUIRED = List.of("Name", "Ticker", "Identifier", "Weight", "Sector");
  static final String CASH = "Cash";
  static final String EQUITY = "Equity";
  static final String OTHER = "Other";
  private final long maxUnzipped;
  private final int maxRows;

  public SpdrCompositionConnector(SectorSources sources,
      @Value("${gt.sector.file.max.bytes:20971520}") long maxBytes,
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

  /** The first release covers US SPDR funds only. */
  @Override
  public boolean supports(Security fund, SecuritySectorConfig config) {
    return FundamentalFeedSupport.isUsListing(fund) && super.supports(fund, config);
  }

  @Override
  protected Set<String> hosts() {
    return Set.of("www.ssga.com");
  }

  @Override
  protected String identifierInPath(String path) {
    String ticker = group(TICKER_PATH, path);
    return ticker == null ? null : ticker.toUpperCase(Locale.ROOT);
  }

  @Override
  protected String validReference(String value) {
    String ticker = value.strip().toUpperCase(Locale.ROOT);
    return TICKER.matcher(ticker).matches() ? ticker : null;
  }

  @Override
  protected CompositionAnswer load(Security fund, Reference reference)
      throws Rejection, IOException, InterruptedException {
    String ticker = reference.value().toLowerCase(Locale.ROOT);
    boolean equityFund = fund.getAssetClass() != null
        && fund.getAssetClass().getCategoryType() == AssetclassType.EQUITIES;
    return parse(download(URL.formatted(ticker)), maxUnzipped, maxRows, equityFund, reference.method());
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
          cash ? null : optional(IssuerSheet.cell(row, sector)), weight(IssuerSheet.cell(row, weight))));
    }
    return holdings(positions, WeightUnit.PERCENT, sheet.asOfDate(), Replication.UNKNOWN, matchMethod);
  }
}
