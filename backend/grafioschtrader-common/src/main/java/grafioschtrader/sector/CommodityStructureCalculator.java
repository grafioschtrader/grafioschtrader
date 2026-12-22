package grafioschtrader.sector;

import static grafioschtrader.sector.LookThroughCalculator.percentage;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import grafioschtrader.reportviews.securityaccount.CommodityStructureDto;
import grafioschtrader.reportviews.securityaccount.CommodityStructureDto.CommodityGroupTotalDto;
import grafioschtrader.reportviews.securityaccount.CommodityStructureDto.CommodityStructureRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.SourceDto;
import grafioschtrader.reportviews.securityaccount.SectorReportInfoDto;
import grafioschtrader.sector.SectorCalculation.CommodityKey;
import grafioschtrader.sector.SectorCalculation.CommodityWeight;
import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.ReportRowType;

/**
 * Pure calculator mapping open {@code COMMODITIES} positions and their published commodity weights to
 * {@link CommodityStructureDto}. Coverage figures are measured gross before netting so short positions do not distort
 * coverage.
 */
public final class CommodityStructureCalculator {

  private static final String PREFIX = "COMMODITIES/";
  private static final Map<CommodityKey, CommodityWeight> FALLBACK_WEIGHTS = Map
      .of(new CommodityKey(CommodityGroup.UNCLASSIFIED, CommodityType.OTHER), CommodityWeight.of(1.0));
  private static final List<ReportRowType> CLOSING_ORDER = List.of(ReportRowType.NON_COMMODITY,
      ReportRowType.UNCLASSIFIED, ReportRowType.LEVERAGE_RESIDUAL, ReportRowType.OUTSIDE_CLASSIFICATION);
  private static final Comparator<SourceDto> SOURCE_ORDER = Comparator
      .comparingDouble((SourceDto s) -> -Math.abs(s.amount())).thenComparing(SourceDto::idSecuritycurrency);

  private CommodityStructureCalculator() {
  }

  /**
   * One valued commodity security position entering the calculation. Multiple accounts holding the same security are
   * combined by {@code idSecuritycurrency}.
   *
   * @param idSecuritycurrency     security id
   * @param name                   display name
   * @param accountValueSecurityMC signed account value in the reporting currency
   * @param leverageFactor         leverage factor of the security
   * @param exposure               signed exposure (notional for CFDs, accountValue * leverage otherwise)
   * @param outsideClassification  true for excluded instruments such as non-investable indices
   * @param weights                published commodity weights, or empty when no profile exists
   */
  public record CommodityPosition(int idSecuritycurrency, String name, double accountValueSecurityMC,
      double leverageFactor, double exposure, boolean outsideClassification,
      Map<CommodityKey, CommodityWeight> weights) {

    public CommodityPosition {
      weights = weights == null ? Map.of() : Map.copyOf(weights);
    }

    private CommodityPosition plus(CommodityPosition other) {
      return new CommodityPosition(idSecuritycurrency, name, accountValueSecurityMC + other.accountValueSecurityMC,
          leverageFactor, exposure + other.exposure, outsideClassification, weights);
    }
  }

  /**
   * Computes the two-level (or group-only) commodity structure, group totals, chart sides and gross coverage figures.
   *
   * @param currency   reporting currency
   * @param positions  open {@code COMMODITIES} positions (no cash)
   * @param groupOnly  true to aggregate concrete commodities to their economic group
   * @param sectorInfo publication metadata and warnings for the commodity positions
   * @return commodity structure report DTO
   */
  public static CommodityStructureDto calculate(String currency, List<CommodityPosition> positions, boolean groupOnly,
      SectorReportInfoDto sectorInfo) {
    List<CommodityPosition> combined = combine(positions);
    double denominator = combined.stream().mapToDouble(CommodityPosition::accountValueSecurityMC).sum();

    Map<CommodityGroup, GroupAccumulator> economicGroups = new EnumMap<>(CommodityGroup.class);
    Map<ReportRowType, RowAccumulator> closings = new EnumMap<>(ReportRowType.class);
    double grossTotal = 0.0;
    double grossGroup = 0.0;
    double grossType = 0.0;
    double grossNonCommodity = 0.0;

    for (CommodityPosition position : combined) {
      if (position.outsideClassification()) {
        double value = position.accountValueSecurityMC();
        SourceDto source = new SourceDto(position.idSecuritycurrency(), position.name(), value, 1.0, value, null,
            value);
        closings.computeIfAbsent(ReportRowType.OUTSIDE_CLASSIFICATION, _ -> new RowAccumulator()).add(value, source);
        continue;
      }

      double value = position.accountValueSecurityMC();
      double exposure = position.exposure();
      double residual = value - exposure;
      if (residual != 0.0) {
        SourceDto source = new SourceDto(position.idSecuritycurrency(), position.name(), value,
            position.leverageFactor(), exposure, null, residual);
        closings.computeIfAbsent(ReportRowType.LEVERAGE_RESIDUAL, _ -> new RowAccumulator()).add(residual, source);
      }

      Map<CommodityKey, CommodityWeight> effectiveWeights = position.weights().isEmpty() ? FALLBACK_WEIGHTS
          : position.weights();
      double absExposure = Math.abs(exposure);
      for (var entry : effectiveWeights.entrySet()) {
        CommodityGroup group = entry.getKey().group();
        CommodityType type = entry.getKey().type();
        CommodityWeight weight = entry.getValue();
        double gross = absExposure * weight.grossWeight();
        grossTotal += gross;
        if (group.isEconomic()) {
          grossGroup += gross;
          if (type != CommodityType.OTHER) {
            grossType += gross;
          }
        } else if (group == CommodityGroup.NON_COMMODITY) {
          grossNonCommodity += gross;
        }

        double amount = exposure * weight.weight();
        SourceDto source = new SourceDto(position.idSecuritycurrency(), position.name(), value,
            position.leverageFactor(), exposure, weight.weight(), amount);
        if (group == CommodityGroup.NON_COMMODITY) {
          closings.computeIfAbsent(ReportRowType.NON_COMMODITY, _ -> new RowAccumulator()).add(amount, source);
        } else if (group == CommodityGroup.UNCLASSIFIED) {
          closings.computeIfAbsent(ReportRowType.UNCLASSIFIED, _ -> new RowAccumulator()).add(amount, source);
        } else if (group.isEconomic()) {
          economicGroups.computeIfAbsent(group, _ -> new GroupAccumulator()).add(type, amount, source);
        }
      }
    }

    List<CommodityStructureRowDto> rows = new ArrayList<>();
    List<CommodityGroupTotalDto> groupTotals = new ArrayList<>();
    ReportSides totalSides = new ReportSides();

    for (CommodityGroup group : CommodityGroup.values()) {
      if (!group.isEconomic()) {
        continue;
      }
      GroupAccumulator acc = economicGroups.get(group);
      if (acc == null) {
        continue;
      }
      double groupAmount = acc.totalAmount();
      ReportSides groupSides = new ReportSides();
      if (groupOnly) {
        String rowId = PREFIX + ReportRowType.COMMODITY_GROUP.name() + "/" + group.name();
        rows.add(new CommodityStructureRowDto(rowId, ReportRowType.COMMODITY_GROUP, group, null, groupAmount,
            percentage(groupAmount, denominator), null, acc.mergedGroupSources()));
        groupSides.add(ReportRowType.COMMODITY_GROUP, groupAmount);
      } else {
        List<Map.Entry<CommodityType, RowAccumulator>> orderedTypes = acc.types.entrySet().stream()
            .sorted(Comparator
                .comparing((Map.Entry<CommodityType, RowAccumulator> e) -> e.getKey() == CommodityType.OTHER)
                .thenComparingDouble(e -> -Math.abs(e.getValue().amount)).thenComparingInt(e -> e.getKey().getValue()))
            .toList();
        for (var typeEntry : orderedTypes) {
          CommodityType type = typeEntry.getKey();
          RowAccumulator typeAcc = typeEntry.getValue();
          String rowId = PREFIX + ReportRowType.COMMODITY_TYPE.name() + "/" + group.name() + "/" + type.name();
          rows.add(new CommodityStructureRowDto(rowId, ReportRowType.COMMODITY_TYPE, group, type, typeAcc.amount,
              percentage(typeAcc.amount, denominator), percentage(typeAcc.amount, groupAmount),
              typeAcc.mergedSources()));
          groupSides.add(ReportRowType.COMMODITY_TYPE, typeAcc.amount);
        }
      }
      totalSides.add(groupSides);
      groupTotals.add(new CommodityGroupTotalDto(group, groupAmount, percentage(groupAmount, denominator),
          groupSides.positive(), groupSides.negative()));
    }

    for (ReportRowType closingType : CLOSING_ORDER) {
      RowAccumulator acc = closings.get(closingType);
      if (acc != null) {
        rows.add(new CommodityStructureRowDto(PREFIX + closingType.name(), closingType, null, null, acc.amount,
            percentage(acc.amount, denominator), null, acc.mergedSources()));
        totalSides.add(closingType, acc.amount);
      }
    }

    Double groupCoverage = grossTotal > 0.0 ? grossGroup * 100.0 / grossTotal : null;
    Double typeCoverage = grossTotal > 0.0 ? grossType * 100.0 / grossTotal : null;
    Double nonCommodityShare = grossTotal > 0.0 ? grossNonCommodity * 100.0 / grossTotal : null;

    return new CommodityStructureDto(currency, groupOnly, rows, groupTotals, denominator, totalSides.positive(),
        totalSides.negative(), totalSides.leverageResidual(), groupCoverage, typeCoverage, nonCommodityShare,
        sectorInfo);
  }

  /** Unrounded sum of all rows (economic + closing), which must reconcile with {@code denominator}. */
  public static double summedRows(CommodityStructureDto structure) {
    return structure.rows().stream().mapToDouble(CommodityStructureRowDto::amount).sum();
  }

  private static List<CommodityPosition> combine(List<CommodityPosition> positions) {
    Map<Integer, CommodityPosition> byId = new TreeMap<>();
    for (CommodityPosition position : positions) {
      byId.merge(position.idSecuritycurrency(), position, CommodityPosition::plus);
    }
    return byId.values().stream().filter(p -> p.accountValueSecurityMC() != 0.0 || p.exposure() != 0.0).toList();
  }

  private static final class RowAccumulator {
    private double amount;
    private final List<SourceDto> sources = new ArrayList<>();

    private void add(double contribution, SourceDto source) {
      amount += contribution;
      sources.add(source);
    }

    private List<SourceDto> mergedSources() {
      return LookThroughCalculator.mergeSources(sources).stream().sorted(SOURCE_ORDER).toList();
    }
  }

  private static final class GroupAccumulator {
    private final Map<CommodityType, RowAccumulator> types = new EnumMap<>(CommodityType.class);

    private void add(CommodityType type, double amount, SourceDto source) {
      types.computeIfAbsent(type, _ -> new RowAccumulator()).add(amount, source);
    }

    private double totalAmount() {
      return types.values().stream().mapToDouble(r -> r.amount).sum();
    }

    private List<SourceDto> mergedGroupSources() {
      List<SourceDto> all = new ArrayList<>();
      types.values().forEach(r -> all.addAll(r.sources));
      return LookThroughCalculator.mergeSources(all).stream().sorted(SOURCE_ORDER).toList();
    }
  }
}
