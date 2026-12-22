package grafioschtrader.connector.sector;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.repository.ProviderValueMapJpaRepository;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HoldingType;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.MappingIterator;
import tools.jackson.dataformat.csv.CsvMapper;
import tools.jackson.dataformat.csv.CsvReadFeature;
import tools.jackson.dataformat.csv.CsvSchema;

/** Reads a whole-fund snapshot. All validation errors refer to the uploaded file without quoting private data. */
@Component
public class HoldingsFileImport {
  private static final String[] HEADER = { "as_of", "isin", "exchange", "ticker", "name", "weight", "asset_class",
      "sector" };
  private static final Pattern DECIMAL = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)");
  private static final CsvMapper CSV = CsvMapper.builder().enable(CsvReadFeature.WRAP_AS_ARRAY).build();
  private static final CsvSchema SCHEMA = CsvSchema.emptySchema().withColumnSeparator(';');
  private final ProviderValueMapJpaRepository mappings;
  private final int maxRows;
  private final int maxBytes;

  public HoldingsFileImport(ProviderValueMapJpaRepository mappings,
      @Value("${gt.sector.holdings.file.max.rows:5000}") int maxRows,
      @Value("${gt.sector.file.max.bytes:20971520}") int maxBytes) {
    this.mappings = mappings;
    this.maxRows = maxRows;
    this.maxBytes = maxBytes;
  }

  /**
   * @param file UTF-8 bytes including the header
   * @return original percentages, ready for the same calculation as an issuer composition
   * @throws DataViolationException for an invalid file, including individual record errors
   */
  public CompositionAnswer parse(byte[] file) {
    if (file == null || file.length == 0 || file.length > maxBytes) {
      throw new DataViolationException("sector.holdings.file", "gt.sector.file.bytes", new Object[] { maxBytes });
    }
    Map<String, String> keys = new HashMap<>();
    mappings.findBySource(SectorSource.HOLDINGS_FILE.getValue())
        .forEach(mapping -> keys.put(mapping.getDataset() + ":" + mapping.getProviderKey(), mapping.getTarget()));
    try {
      String csv = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file)).toString();
      try (MappingIterator<String[]> rows = CSV.readerFor(String[].class).with(SCHEMA)
          .readValues(csv.startsWith("\uFEFF") ? csv.substring(1) : csv)) {
        return read(rows, keys);
      }
    } catch (CharacterCodingException _) {
      throw new DataViolationException("sector.holdings.file", "gt.sector.file.encoding", null);
    } catch (JacksonException e) {
      throw new DataViolationException("sector.holdings.file", "gt.sector.file.columns",
          new Object[] { e.getLocation() == null ? 1 : e.getLocation().getLineNr() });
    }
  }

  private CompositionAnswer read(MappingIterator<String[]> rows, Map<String, String> keys) {
    if (!rows.hasNextValue() || !Arrays.equals(HEADER, rows.nextValue())) {
      throw new DataViolationException("sector.holdings.file", "gt.sector.file.header", null);
    }
    var errors = new DataViolationException();
    List<RawPosition> positions = new ArrayList<>();
    LocalDate asOf = null;
    int count = 0;
    while (rows.hasNextValue()) {
      if (++count > maxRows) {
        throw new DataViolationException("sector.holdings.file", "gt.sector.file.rows", new Object[] { maxRows });
      }
      int line = rows.parser().currentTokenLocation().getLineNr();
      String[] fields = rows.nextValue();
      if (fields.length != HEADER.length) {
        errors.addDataViolation("sector.holdings.file", "gt.sector.file.columns", line);
        continue;
      }
      Arrays.setAll(fields, i -> fields[i].strip());
      try {
        LocalDate date = LocalDate.parse(fields[0]);
        if (asOf != null && !asOf.equals(date)) {
          errors.addDataViolation("sector.holdings.file", "gt.sector.file.date", line);
        } else {
          asOf = date;
        }
      } catch (DateTimeParseException _) {
        errors.addDataViolation("sector.holdings.file", "gt.sector.file.date", line);
      }
      positions.add(position(fields, keys, line, errors));
    }
    if (errors.hasErrors()) {
      throw errors;
    }
    if (positions.isEmpty()) {
      throw new DataViolationException("sector.holdings.file", "gt.sector.file.empty", null);
    }
    return new CompositionAnswer(SectorOutcome.VALID, new HoldingsContent(positions), WeightUnit.PERCENT,
        WeightBasis.WHOLE_FUND, true, asOf, null, Replication.UNKNOWN, null, null, null, 0);
  }

  private RawPosition position(String[] f, Map<String, String> keys, int line, DataViolationException errors) {
    String target = keys.get("assetClass:" + f[6]);
    HoldingType type = target == null ? null : HoldingType.valueOf(target);
    String isin = EquityIdentifiers.validIsin(f[1]);
    if (!f[1].isEmpty() && isin == null) {
      errors.addDataViolation("sector.holdings.file", "gt.sector.file.isin", line);
    } else if (isin == null && (type == HoldingType.BOND || type == HoldingType.CONVERTIBLE_BOND)) {
      if (f[4].isEmpty()) {
        errors.addDataViolation("sector.holdings.file", "gt.sector.file.bond", line);
      }
    } else if (isin == null && type != HoldingType.NON_EQUITY && (f[2].isEmpty() || f[3].isEmpty())) {
      errors.addDataViolation("sector.holdings.file", "gt.sector.file.identity", line);
    }
    if (!f[2].isEmpty() && !keys.containsKey("exchange:" + f[2])) {
      errors.addDataViolation("sector.holdings.file", "gt.sector.file.exchange", line);
    }
    if (f[3].length() > 30 || f[4].length() > 120 || "-".equals(f[3])) {
      errors.addDataViolation("sector.holdings.file", "gt.sector.file.text", line);
    }
    if (type == null) {
      errors.addDataViolation("sector.holdings.file", "gt.sector.file.asset", line);
    } else if (!f[7].isEmpty()) {
      String sector = keys.get(type.sectorDataset() + ":" + f[7]);
      if (sector == null || type == HoldingType.EQUITY && EconomicSector.valueOf(sector).isDebtOnly()) {
        errors.addDataViolation("sector.holdings.file", "gt.sector.file.sector", line);
      }
    }
    double weight = DECIMAL.matcher(f[5]).matches() ? Double.parseDouble(f[5]) : Double.NaN;
    if (!Double.isFinite(weight)) {
      errors.addDataViolation("sector.holdings.file", "gt.sector.file.weight", line);
    }
    return new RawPosition(isin, optional(f[2]), optional(f[3]), optional(f[4]), null, f[6], optional(f[7]), weight,
        null);
  }

  private static String optional(String value) {
    return value.isEmpty() ? null : value;
  }
}
