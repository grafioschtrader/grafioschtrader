package grafioschtrader.connector.sector;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import grafioschtrader.connector.sector.EquityIssueKey.Listing;
import tools.jackson.databind.MappingIterator;
import tools.jackson.dataformat.csv.CsvMapper;
import tools.jackson.dataformat.csv.CsvSchema;

/**
 * Offline equity lookup for one repository revision. Multiple rows must agree on the ISIN and the sector. A row marked
 * as delisted only counts when no listed row exists for the same key: the index keeps delisted rows of former
 * companies under a reused symbol or a wrong ISIN, which would otherwise make a well-known equity ambiguous.
 */
final class FinanceDatabaseIndex {

  private static final CsvMapper CSV = CsvMapper.builder().build();

  // Only these MIC-specific suffixes occur in the FinanceDatabase equity files. Strip before normalising separators.
  private static final Map<String, String> SUFFIX = suffixes();

  private final Rows<String> byIsin = new Rows<>();
  private final Rows<Listing> byListing = new Rows<>();

  private static Map<String, String> suffixes() {
    Map<String, String> suffixes = new HashMap<>();
    String pairs = """
        XAMS:AS XASX:AX ASEX:AT XBER:BE XBRU:BR XBOM:BO XBUD:BD XBUE:BA XBOG:CL XCAI:CA XCNQ:CN XCSE:CO XDFM:AE
        DSMD:QA XDUS:DU XSWX:SW XFRA:F XETR:DE XHAM:HM XHAN:HA XHEL:HE XHKG:HK XICE:IC XDUB:IR XIST:IS XIDX:JK
        XJSE:JO XJPX:T XKLS:KL XKOS:KQ XKRX:KS XKUW:KW XLIS:LS XLON:L XMAD:MC MISX:ME XMEX:MX XMIL:MI XMUN:MU
        XNSE:NS XNZE:NZ XOSL:OL XPAR:PA XPRA:PR BVMF:SA XSAU:SR XSES:SI XBKK:BK XSGO:SN XSHG:SS XSHE:SZ XSTO:ST
        XSTU:SG XTAI:TW XTAE:TA XTSE:TO ROCO:TWO XTSX:V XWBO:VI XWAR:WA
        """;
    for (String pair : pairs.split("\\s+")) {
      suffixes.put(pair.substring(0, 4), "." + pair.substring(5));
    }
    return Map.copyOf(suffixes);
  }

  /** In particular, skip the multiline summary column. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  private record EquityRow(String symbol, String mic, String sector, String isin, String country, String delisted) {
  }

  /** The country is the ISO code where the name is known, else the name as the index spells it. */
  record Match(String isin, String sector, String country, boolean ambiguous) {

    Match combine(Match other) {
      if (other == null) {
        return this;
      }
      boolean conflict = ambiguous || other.ambiguous || differs(isin, other.isin) || differs(sector, other.sector);
      return new Match(isin == null ? other.isin : isin, sector == null ? other.sector : sector,
          country == null ? other.country : country, conflict);
    }

    private static boolean differs(String first, String second) {
      return first != null && second != null && !first.equals(second);
    }
  }

  private static String country(String value) {
    String code = EquityIdentifiers.countryCode(value);
    return code != null || value == null || value.isBlank() ? code : value.strip();
  }

  void read(Path file) {
    try (MappingIterator<EquityRow> rows = CSV.readerFor(EquityRow.class).with(CsvSchema.emptySchema().withHeader())
        .readValues(file.toFile())) {
      while (rows.hasNextValue()) {
        EquityRow row = rows.nextValue();
        String isin = EquityIdentifiers.validIsin(row.isin());
        String sector = row.sector() == null || row.sector().isBlank() ? null : row.sector().strip();
        Match match = new Match(isin, sector, country(row.country()), false);
        boolean delisted = row.delisted() != null && "true".equalsIgnoreCase(row.delisted().strip());
        if (isin != null) {
          byIsin.merge(isin, match, delisted);
        }
        Listing listing = listing(row);
        if (listing != null) {
          byListing.merge(listing, match, delisted);
        }
      }
    }
  }

  private static Listing listing(EquityRow row) {
    if (row.mic() == null || row.symbol() == null) {
      return null;
    }
    String mic = row.mic().strip().toUpperCase(Locale.ROOT);
    String symbol = row.symbol().strip().toUpperCase(Locale.ROOT);
    String suffix = SUFFIX.get(mic);
    if (suffix != null && symbol.endsWith(suffix)) {
      symbol = symbol.substring(0, symbol.length() - suffix.length());
    }
    return EquityIdentifiers.listing(mic, symbol);
  }

  boolean containsEquity(String isin) {
    Match match = byIsin.get(isin);
    return match != null && !match.ambiguous();
  }

  Match match(EquityIssueKey key) {
    Match result = new Match(key.isin(), null, null, false);
    for (Listing listing : key.listings()) {
      result = result.combine(byListing.get(listing));
    }
    return result.combine(byIsin.get(result.isin()));
  }

  /** Rows of one key, listed and delisted apart, so that a listed row supersedes every delisted row of its key. */
  private static final class Rows<K> {
    private final Map<K, Match> listed = new HashMap<>();
    private final Map<K, Match> delisted = new HashMap<>();

    void merge(K key, Match match, boolean isDelisted) {
      (isDelisted ? delisted : listed).merge(key, match, Match::combine);
    }

    Match get(K key) {
      Match match = listed.get(key);
      return match == null ? delisted.get(key) : match;
    }
  }
}
