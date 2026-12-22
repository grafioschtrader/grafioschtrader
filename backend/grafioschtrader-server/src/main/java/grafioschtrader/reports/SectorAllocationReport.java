package grafioschtrader.reports;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.reportviews.securityaccount.SectorAllocationDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.AssetclassTotalDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.ContributionDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.CoverageDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.ProfileDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.RowDto;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.sector.ReportSides;
import grafioschtrader.sector.SectorReportDataService;
import grafioschtrader.sector.SectorReportDataService.Classification;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.ReportRowType;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorMacroGroup;

/**
 * Attributes signed account values first to asset classes and then to the sectors of the current publications at the
 * requested valuation date. A position reports under the asset class of the held instrument; only a multi-asset fund
 * splits its known sleeves into the equity and bond classes, so a share and a bond of the same issuer show the same
 * sector in two branches.
 */
@Service
public class SectorAllocationReport {
  private final SecurityGroupByAssetclassWithCashReport valuation;
  private final SectorReportDataService data;

  public SectorAllocationReport(SecurityGroupByAssetclassWithCashReport valuation, SectorReportDataService data) {
    this.valuation = valuation;
    this.data = data;
  }

  /**
   * Splits the account values of the scope across asset classes and, within each class, across sectors or macro groups.
   * Securities and cash are always valued together, so switching the cash option changes only the cash rows and the
   * denominator.
   *
   * @param idPortfolio portfolio of the active tenant, null for all its portfolios
   * @param untilDate   valuation date
   * @param includeCash include cash account balances in the rows and denominator
   * @param macroGroups group economic sectors by their sensitivity to the economic cycle
   * @return allocation with class totals, contributions, gross coverage and publication dates
   * @throws Exception if the underlying position report fails
   */
  @Transactional(readOnly = true)
  public SectorAllocationDto getAllocation(Integer idPortfolio, LocalDate untilDate, boolean includeCash,
      boolean macroGroups) throws Exception {
    // Always price cash and securities together. Only the allocation below decides which balances to include. A
    // position closed at the valuation date has neither value nor exposure, so closed positions are never requested.
    var summary = idPortfolio == null ? valuation.getSecurityPositionGrandSummaryIdTenant(false, untilDate)
        : valuation.getSecurityPositionGrandSummaryIdPortfolio(idPortfolio, false, untilDate);
    var positions = summary.securityPositionGroupSummaryList.stream()
        .flatMap(group -> group.securityPositionSummaryList.stream()).toList();
    var classifications = data.load(positions);
    var allocation = new Allocation(macroGroups);
    for (var position : positions) {
      Integer id = position.getSecurity().getId();
      double exposure = SectorReportDataService.positionExposure(position);
      if ((position.accountValueSecurityMC != 0 || exposure != 0) && (id > 0 || includeCash)) {
        allocation.add(position, classifications.get(id), exposure);
      }
    }
    var rows = allocation.rows();
    var sides = new ReportSides();
    rows.forEach(row -> sides.add(row.rowType(), row.amount()));
    return new SectorAllocationDto(summary.currency, rows, allocation.totals(rows), allocation.denominator,
        sides.positive(), sides.negative(), sides.leverageResidual(), allocation.coverage(),
        data.reportInfo(positions, classifications, untilDate));
  }

  /**
   * Identifies a leaf: asset class first, then the business sectors or macro groups, debt categories and the other
   * kinds of row in the order of {@link ReportRowType}.
   */
  private record RowKey(AssetclassType assetclassType, ReportRowType type, EconomicSector sector,
      SectorMacroGroup macroGroup) {
    private static final Comparator<RowKey> ORDER = Comparator
        .comparing(RowKey::assetclassType, Comparator.nullsLast(Comparator.naturalOrder()))
        .thenComparingInt(RowKey::rank).thenComparing(RowKey::sector, Comparator.nullsLast(Comparator.naturalOrder()))
        .thenComparing(RowKey::macroGroup, Comparator.nullsLast(Comparator.naturalOrder()));

    /** Debt categories follow the business sectors in sector and in macro mode. */
    private int rank() {
      if (type == ReportRowType.MACRO_GROUP || type == ReportRowType.SECTOR && sector.macroGroup() != null) {
        return 0;
      }
      return type == ReportRowType.SECTOR ? 1 : 2 + type.ordinal();
    }

    private static RowKey of(AssetclassType assetclassType, EconomicSector sector, boolean macroGroups) {
      return switch (sector) {
      case NON_EQUITY -> new RowKey(assetclassType, ReportRowType.NON_EQUITY, sector, null);
      case UNCLASSIFIED -> new RowKey(assetclassType, ReportRowType.UNCLASSIFIED, sector, null);
      case SOVEREIGN, GOVERNMENT_RELATED, CORPORATE_UNSPECIFIED -> new RowKey(assetclassType, ReportRowType.SECTOR,
          sector, null);
      default -> macroGroups ? new RowKey(assetclassType, ReportRowType.MACRO_GROUP, null, sector.macroGroup())
          : new RowKey(assetclassType, ReportRowType.SECTOR, sector, null);
      };
    }

    /** Enum names joined by a slash, such as EQUITIES/SECTOR/TECHNOLOGY; unique within one answer. */
    private String rowId() {
      var id = new StringBuilder(assetclassType == null ? "NONE" : assetclassType.name()).append('/').append(type);
      if (type == ReportRowType.SECTOR) {
        id.append('/').append(sector);
      } else if (type == ReportRowType.MACRO_GROUP) {
        id.append('/').append(macroGroup);
      }
      return id.toString();
    }
  }

  /** One accumulator per request. Gross coverage is measured before combining contributions in a row. */
  private static class Allocation {
    private final boolean macroGroups;
    private final Map<RowKey, List<ContributionDto>> contributions = new TreeMap<>(RowKey.ORDER);
    private double denominator;
    private double economic;
    private double canonical;
    private double categoryEstimate;
    private double sovereign;
    private double governmentRelated;
    private double corporateUnspecified;
    private double nonEquity;
    private double unclassified;

    private Allocation(boolean macroGroups) {
      this.macroGroups = macroGroups;
    }

    private void add(SecurityPositionSummary position, Classification classification, double exposure) {
      var security = position.getSecurity();
      AssetclassType held = security.getAssetClass().getCategoryType();
      double value = position.accountValueSecurityMC;
      denominator += value;
      if (security.getId() < 0) {
        addBalance(held, ReportRowType.CASH, position, value, null, value);
      } else if (SectorReportDataService.outsideClassification(security)) {
        addBalance(held, ReportRowType.OUTSIDE_CLASSIFICATION, position, value, null, value);
      } else {
        addClassified(position, held, classification, exposure);
      }
    }

    /**
     * Attributes the exposure to the published entries. Each entry is a contribution of its own, so the canonical
     * equity and the provider bond part of a mixed fund stay distinct even in the same sector. A CFD passes its
     * notional; every other position passes the account value times the leverage factor.
     */
    private void addClassified(SecurityPositionSummary position, AssetclassType held, Classification classification,
        double exposure) {
      var security = position.getSecurity();
      double value = position.accountValueSecurityMC;
      classification.weights().forEach((key, weight) -> {
        AssetclassType reporting = key.sleeve().reportingClass(held);
        if (weight.grossWeight() > 0) {
          addCoverage(key.sector(), weight.sectorAssignment(), Math.abs(exposure) * weight.grossWeight());
        }
        double amount = exposure * weight.weight();
        if (amount != 0) {
          contributions.computeIfAbsent(RowKey.of(reporting, key.sector(), macroGroups), _ -> new ArrayList<>())
              .add(new ContributionDto(security.getId(), security.getName(), value, security.getLeverageFactor(),
                  exposure, key.sector(), weight.weight(), amount, classification.profileFor(key, weight, held)));
        }
      });
      if (value != exposure) {
        addBalance(held, ReportRowType.LEVERAGE_RESIDUAL, position, value - exposure, classification.profile(),
            exposure);
      }
    }

    private void addBalance(AssetclassType held, ReportRowType type, SecurityPositionSummary position, double amount,
        ProfileDto profile, double exposure) {
      var security = position.getSecurity();
      contributions.computeIfAbsent(new RowKey(held, type, null, null), _ -> new ArrayList<>())
          .add(new ContributionDto(security.getId(), security.getName(), position.accountValueSecurityMC,
              type == ReportRowType.LEVERAGE_RESIDUAL ? security.getLeverageFactor() : 1.0, exposure, null, null,
              amount, profile));
    }

    private void addCoverage(EconomicSector sector, SectorAssignment assignment, double gross) {
      switch (sector) {
      case SOVEREIGN -> sovereign += gross;
      case GOVERNMENT_RELATED -> governmentRelated += gross;
      case CORPORATE_UNSPECIFIED -> corporateUnspecified += gross;
      case NON_EQUITY -> nonEquity += gross;
      case UNCLASSIFIED -> unclassified += gross;
      default -> {
        economic += gross;
        if (assignment == SectorAssignment.CANONICAL) {
          canonical += gross;
        } else if (assignment == SectorAssignment.CATEGORY_ESTIMATE) {
          categoryEstimate += gross;
        }
      }
      }
    }

    private CoverageDto coverage() {
      double gross = economic + sovereign + governmentRelated + corporateUnspecified + nonEquity + unclassified;
      return new CoverageDto(percentage(economic, gross), percentage(canonical, economic),
          percentage(categoryEstimate, economic), percentage(sovereign, gross), percentage(governmentRelated, gross),
          percentage(corporateUnspecified, gross), percentage(nonEquity, gross), percentage(unclassified, gross));
    }

    private List<RowDto> rows() {
      Map<AssetclassType, Double> classTotals = new LinkedHashMap<>();
      contributions.forEach((key, list) -> classTotals.merge(key.assetclassType(), sum(list), Double::sum));
      return contributions.entrySet().stream().map(entry -> {
        var key = entry.getKey();
        double amount = sum(entry.getValue());
        return new RowDto(key.rowId(), key.assetclassType(), key.type(), key.sector(), key.macroGroup(), amount,
            percentage(amount, denominator), percentage(amount, classTotals.get(key.assetclassType())),
            entry.getValue());
      }).toList();
    }

    /** Class totals in the order of the leaves, each the sum of its leaves and split into the sides of the chart. */
    private List<AssetclassTotalDto> totals(List<RowDto> rows) {
      Map<AssetclassType, Double> classTotals = new LinkedHashMap<>();
      Map<AssetclassType, ReportSides> classSides = new HashMap<>();
      rows.forEach(row -> {
        classTotals.merge(row.assetclassType(), row.amount(), Double::sum);
        classSides.computeIfAbsent(row.assetclassType(), _ -> new ReportSides()).add(row.rowType(), row.amount());
      });
      return classTotals.entrySet().stream()
          .map(e -> AssetclassTotalDto.of(e.getKey(), e.getValue(), classSides.get(e.getKey()), denominator)).toList();
    }

    private static double sum(List<ContributionDto> contributions) {
      return contributions.stream().mapToDouble(ContributionDto::amount).sum();
    }

    private static Double percentage(double amount, double total) {
      return total > 0 ? amount * 100.0 / total : null;
    }
  }
}
