package grafioschtrader.sector;

import static grafioschtrader.sector.LookThroughCalculator.percentage;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import grafioschtrader.reportviews.securityaccount.BondStructureDto;
import grafioschtrader.reportviews.securityaccount.BondStructureDto.BondStructureRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.ClosingRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.CompanyRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.IssueDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.SourceDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.AssetclassTotalDto;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.BondIssuerType;
import grafioschtrader.types.MarketClass;
import grafioschtrader.types.ReportRowType;

/**
 * Regroups the debt reporting classes of a calculated {@link LookThroughDto} by bond issuer type and the market class
 * of the issuer's country. Closing rows carry over from the look-through and any equity held inside a bond class closes
 * as {@link ReportRowType#NON_BOND}, so each bond class reconciles with its look-through class total.
 */
public final class BondStructureCalculator {
  private static final Set<AssetclassType> BOND_CLASSES = EnumSet.of(AssetclassType.FIXED_INCOME,
      AssetclassType.CONVERTIBLE_BOND);
  private static final Comparator<GroupKey> GROUP_ORDER = Comparator.comparing(GroupKey::issuerType)
      .thenComparingInt(k -> k.marketClass() == null ? Integer.MAX_VALUE : k.marketClass().getValue());
  private static final Comparator<SourceDto> SOURCE_ORDER = Comparator
      .comparingDouble((SourceDto s) -> -Math.abs(s.amount())).thenComparing(SourceDto::idSecuritycurrency);

  private BondStructureCalculator() {
  }

  /**
   * Regroups the fixed-income and convertible-bond classes of {@code lookThrough}.
   *
   * @param lookThrough   calculated look-through for the reporting scope
   * @param marketClasses market class assignment by ISO 3166 alpha-2 country code
   * @return bond structure rows, class totals, chart side totals and coverage figures
   */
  public static BondStructureDto calculate(LookThroughDto lookThrough, Map<String, MarketClass> marketClasses) {
    List<AssetclassType> classes = lookThrough.assetclassTotals().stream()
        .map(LookThroughDto.AssetclassTotalDto::assetclassType).filter(cls -> cls != null && BOND_CLASSES.contains(cls))
        .toList();

    Map<AssetclassType, ClassAccumulator> byClass = new LinkedHashMap<>();
    for (AssetclassType cls : classes) {
      byClass.put(cls, new ClassAccumulator(cls));
    }

    for (CompanyRowDto company : lookThrough.companies()) {
      ClassAccumulator acc = byClass.get(company.assetclassType());
      if (acc == null) {
        continue;
      }
      for (IssueDto item : company.issues()) {
        if (item.rowType() == ReportRowType.BOND_ISSUER) {
          BondIssuerType issuerType = BondIssuerType.of(item.sector());
          MarketClass marketClass = item.countryCode() == null ? null : marketClasses.get(item.countryCode());
          double local = item.localCurrencyAmount() != null ? item.localCurrencyAmount() : 0.0;
          double hard = item.hardCurrencyAmount() != null ? item.hardCurrencyAmount() : 0.0;
          double unknown = item.unknownCurrencyAmount() != null ? item.unknownCurrencyAmount()
              : item.amount() - local - hard;
          acc.addBondGroup(issuerType, marketClass, item.amount(), local, hard, unknown, item.sources());
        } else if (item.rowType() == ReportRowType.LISTING) {
          acc.addClosing(ReportRowType.NON_BOND, item.amount(), item.sources());
        }
      }
    }

    for (ClosingRowDto closing : lookThrough.closingRows()) {
      ClassAccumulator acc = byClass.get(closing.assetclassType());
      if (acc != null) {
        acc.addClosing(closing.rowType(), closing.amount(), closing.sources());
      }
    }

    double denominator = byClass.values().stream().mapToDouble(ClassAccumulator::total).sum();
    List<BondStructureRowDto> rows = new ArrayList<>();
    List<AssetclassTotalDto> assetclassTotals = new ArrayList<>();
    var totalSides = new ReportSides();

    for (ClassAccumulator acc : byClass.values()) {
      double classTotal = acc.total();
      List<BondStructureRowDto> classRows = acc.buildRows(denominator, classTotal);
      var classSides = new ReportSides();
      classRows.forEach(row -> classSides.add(row.rowType(), row.amount()));
      totalSides.add(classSides);
      rows.addAll(classRows);
      assetclassTotals.add(AssetclassTotalDto.of(acc.assetclassType, classTotal, classSides, denominator));
    }

    double bondGroupGross = 0.0;
    double knownIssuerTypeGross = 0.0;
    double knownMarketClassGross = 0.0;
    for (BondStructureRowDto row : rows) {
      if (row.rowType() == ReportRowType.BOND_GROUP) {
        double abs = Math.abs(row.amount());
        bondGroupGross += abs;
        if (row.issuerType() != BondIssuerType.UNKNOWN) {
          knownIssuerTypeGross += abs;
        }
        if (row.marketClass() != null) {
          knownMarketClassGross += abs;
        }
      }
    }
    Double issuerTypeCoverage = bondGroupGross > 0 ? knownIssuerTypeGross * 100.0 / bondGroupGross : null;
    Double marketClassCoverage = bondGroupGross > 0 ? knownMarketClassGross * 100.0 / bondGroupGross : null;

    return new BondStructureDto(lookThrough.currency(), rows, assetclassTotals, denominator, totalSides.positive(),
        totalSides.negative(), totalSides.leverageResidual(), issuerTypeCoverage, marketClassCoverage,
        lookThrough.sectorInfo());
  }

  /** Unrounded sum of every bond-group and closing row in one reporting class. */
  public static double summedClassRows(BondStructureDto structure, AssetclassType assetclassType) {
    return structure.rows().stream().filter(r -> r.assetclassType() == assetclassType)
        .mapToDouble(BondStructureRowDto::amount).sum();
  }

  private record GroupKey(BondIssuerType issuerType, MarketClass marketClass) {
    String rowId(AssetclassType cls) {
      return cls.name() + "/" + ReportRowType.BOND_GROUP + "/" + issuerType.name() + "/"
          + (marketClass == null ? "MARKET_CLASS_NONE" : marketClass.name());
    }
  }

  private static final class RowAccumulator {
    private double amount;
    private double localCurrencyAmount;
    private double hardCurrencyAmount;
    private double unknownCurrencyAmount;
    private final List<SourceDto> sources = new ArrayList<>();

    private void add(double contribution, double local, double hard, double unknown, List<SourceDto> addedSources) {
      amount += contribution;
      localCurrencyAmount += local;
      hardCurrencyAmount += hard;
      unknownCurrencyAmount += unknown;
      if (addedSources != null) {
        sources.addAll(addedSources);
      }
    }

    private List<SourceDto> mergedSources(boolean sortByAmount) {
      List<SourceDto> merged = LookThroughCalculator.mergeSources(sources);
      return sortByAmount ? merged.stream().sorted(SOURCE_ORDER).toList() : merged;
    }
  }

  private static final class ClassAccumulator {
    private final AssetclassType assetclassType;
    private final Map<GroupKey, RowAccumulator> groups = new HashMap<>();
    private final Map<ReportRowType, RowAccumulator> closings = new EnumMap<>(ReportRowType.class);

    private ClassAccumulator(AssetclassType assetclassType) {
      this.assetclassType = assetclassType;
    }

    private void addBondGroup(BondIssuerType issuerType, MarketClass marketClass, double amount, double local,
        double hard, double unknown, List<SourceDto> sources) {
      groups.computeIfAbsent(new GroupKey(issuerType, marketClass), _ -> new RowAccumulator()).add(amount, local, hard,
          unknown, sources);
    }

    private void addClosing(ReportRowType rowType, double amount, List<SourceDto> sources) {
      closings.computeIfAbsent(rowType, _ -> new RowAccumulator()).add(amount, 0.0, 0.0, 0.0, sources);
    }

    private double total() {
      double groupSum = groups.values().stream().mapToDouble(r -> r.amount).sum();
      double closingSum = closings.values().stream().mapToDouble(r -> r.amount).sum();
      return groupSum + closingSum;
    }

    private List<BondStructureRowDto> buildRows(double denominator, double classTotal) {
      List<BondStructureRowDto> result = new ArrayList<>();
      groups.entrySet().stream().sorted(Map.Entry.comparingByKey(GROUP_ORDER)).forEach(entry -> {
        GroupKey key = entry.getKey();
        RowAccumulator acc = entry.getValue();
        result.add(new BondStructureRowDto(key.rowId(assetclassType), assetclassType, ReportRowType.BOND_GROUP,
            key.issuerType(), key.marketClass(), acc.amount, percentage(acc.amount, denominator),
            percentage(acc.amount, classTotal), acc.mergedSources(true), acc.localCurrencyAmount,
            acc.hardCurrencyAmount, acc.unknownCurrencyAmount));
      });
      addClosingRow(result, ReportRowType.NON_BOND, denominator, classTotal);
      for (ReportRowType type : LookThroughCalculator.CLOSING_ORDER) {
        addClosingRow(result, type, denominator, classTotal);
      }
      return result;
    }

    private void addClosingRow(List<BondStructureRowDto> result, ReportRowType type, double denominator,
        double classTotal) {
      RowAccumulator acc = closings.get(type);
      if (acc != null) {
        result.add(new BondStructureRowDto(assetclassType.name() + "/" + type.name(), assetclassType, type, null, null,
            acc.amount, percentage(acc.amount, denominator), percentage(acc.amount, classTotal),
            acc.mergedSources(false), null, null, null));
      }
    }
  }
}
