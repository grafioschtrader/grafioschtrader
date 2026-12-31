package grafioschtrader.connector.sector;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import grafioschtrader.entities.Security;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.WeightUnit;

/**
 * Reads the constituents of an Xtrackers fund from the XLSX export of DWS, addressed by the fund ISIN. The weights are
 * fractions. For the swap-based funds the file lists the substitute basket, which the replication rule keeps out of the
 * published composition. DWS states no weight for futures and warrants; the weights of the other positions already add up
 * to the whole fund.
 */
@Component
public class XtrackersCompositionConnector extends IssuerCompositionConnector {
  private static final String URL = "https://etf.deutsche-am.com/etfdata/export/CHE/ENG/excel/product/constituent/%s/";
  private static final Pattern ISIN_PATH = Pattern.compile("/([A-Za-z]{2}[A-Za-z0-9]{9}[0-9])(?=[-/_.]|$)");
  private static final List<String> REQUIRED = List.of("ISIN", "Exchange", "Type of Security", "Weighting");
  /** Types of security that may come without a weight, in lower case. */
  private static final Set<String> WEIGHTLESS_TYPES = Set.of("future", "futures", "warrant", "warrants");
  private final long maxUnzipped;
  private final int maxRows;

  public XtrackersCompositionConnector(SectorSources sources,
      @Value("${gt.sector.file.max.bytes:20971520}") long maxBytes,
      @Value("${gt.sector.file.max.unzipped.bytes:104857600}") long maxUnzipped,
      @Value("${gt.sector.holdings.file.max.rows:5000}") int maxRows) {
    super(sources, maxBytes);
    this.maxUnzipped = maxUnzipped;
    this.maxRows = maxRows;
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.XTRACKERS;
  }

  @Override
  protected Set<String> hosts() {
    return Set.of("etf.dws.com", "etf.deutscheam.com", "etf.deutsche-am.com");
  }

  @Override
  protected String identifierInPath(String path) {
    String candidate = group(ISIN_PATH, path);
    return candidate == null ? null : EquityIdentifiers.validIsin(candidate);
  }

  @Override
  protected String validReference(String value) {
    return EquityIdentifiers.validIsin(value);
  }

  @Override
  protected CompositionAnswer load(Security fund, Reference reference)
      throws Rejection, IOException, InterruptedException {
    return parse(download(URL.formatted(reference.value())), maxUnzipped, maxRows, reference.method());
  }

  /**
   * @param xlsx        the downloaded workbook
   * @param maxUnzipped decompressed size limit
   * @param maxRows     row limit
   * @param matchMethod how the fund ISIN was obtained
   * @return the constituent list as fractions, without the futures and warrants that have no weight
   * @throws Rejection when a limit is exceeded, the header is missing or the weight of another position is not published
   */
  static CompositionAnswer parse(byte[] xlsx, long maxUnzipped, int maxRows, SectorMatchMethod matchMethod)
      throws Rejection {
    List<List<String>> rows = IssuerSheet.read(xlsx, maxUnzipped, maxRows);
    IssuerSheet sheet = IssuerSheet.locate(rows, REQUIRED);
    int isin = sheet.column("ISIN");
    int exchange = sheet.column("Exchange");
    int type = sheet.column("Type of Security");
    int weighting = sheet.column("Weighting");
    int name = sheet.optionalColumn("Name");
    int industry = sheet.optionalColumn("Industry Classification");
    List<RawPosition> positions = new ArrayList<>();
    boolean skipped = false;
    for (List<String> row : sheet.dataRows()) {
      if (missing(IssuerSheet.cell(row, isin)) && missing(IssuerSheet.cell(row, type))
          && missing(IssuerSheet.cell(row, weighting))) {
        // Notes below the list carry neither an identifier nor a weight.
        continue;
      }
      if (missing(IssuerSheet.cell(row, weighting)) && isWeightlessType(IssuerSheet.cell(row, type))) {
        skipped = true;
        continue;
      }
      positions.add(new RawPosition(EquityIdentifiers.validIsin(IssuerSheet.cell(row, isin)),
          optional(IssuerSheet.cell(row, exchange)), null, optional(IssuerSheet.cell(row, name)), null,
          optional(IssuerSheet.cell(row, type)), optional(IssuerSheet.cell(row, industry)),
          weight(IssuerSheet.cell(row, weighting)), null));
    }
    if (skipped && positions.isEmpty()) {
      throw new Rejection(SectorOutcome.INSUFFICIENT, "Missing weight");
    }
    LocalDate asOf = sheet.asOfDate();
    return holdings(positions, WeightUnit.FRACTION, asOf, Replication.UNKNOWN, matchMethod);
  }

  private static boolean isWeightlessType(String type) {
    return !missing(type) && WEIGHTLESS_TYPES.contains(type.strip().toLowerCase(Locale.ROOT));
  }
}
