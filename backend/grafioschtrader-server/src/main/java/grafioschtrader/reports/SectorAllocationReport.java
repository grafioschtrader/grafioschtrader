package grafioschtrader.reports;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.reportviews.securityaccount.SectorAllocationDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.ContributionDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.CoverageDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.ProfileDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.RowDto;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.sector.SectorReportDataService;
import grafioschtrader.sector.SectorReportDataService.Classification;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.ReportRowType;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorMacroGroup;

/** Attributes signed account values to the sectors of the current publications at the requested valuation date. */
@Service
public class SectorAllocationReport {
  private final SecurityGroupByAssetclassWithCashReport valuation;
  private final SectorReportDataService data;

  public SectorAllocationReport(SecurityGroupByAssetclassWithCashReport valuation, SectorReportDataService data) {
    this.valuation = valuation;
    this.data = data;
  }

  /**
   * Splits the account values of the scope across sectors or macro groups. Securities and cash are always valued
   * together, so switching the cash option changes only the cash row and the denominator.
   *
   * @param idPortfolio           portfolio of the active tenant, null for all its portfolios
   * @param includeClosedPosition include closed positions in the underlying valuation
   * @param untilDate             valuation date
   * @param includeCash           include cash account balances in the rows and denominator
   * @param macroGroups           group economic sectors by their sensitivity to the economic cycle
   * @return allocation with contributions, gross coverage and publication dates
   * @throws Exception if the underlying position report fails
   */
  @Transactional(readOnly = true)
  public SectorAllocationDto getAllocation(Integer idPortfolio, boolean includeClosedPosition, LocalDate untilDate,
      boolean includeCash, boolean macroGroups) throws Exception {
    // Always price cash and securities together. Only the allocation below decides which balances to include.
    var summary = idPortfolio == null
        ? valuation.getSecurityPositionGrandSummaryIdTenant(includeClosedPosition, untilDate)
        : valuation.getSecurityPositionGrandSummaryIdPortfolio(idPortfolio, includeClosedPosition, untilDate);
    var positions = summary.securityPositionGroupSummaryList.stream()
        .flatMap(group -> group.securityPositionSummaryList.stream()).toList();
    var classifications = data.load(positions);
    var allocation = new Allocation();
    for (var position : positions) {
      Integer id = position.getSecurity().getId();
      if (position.accountValueSecurityMC != 0 && (id > 0 || includeCash)) {
        allocation.add(position, classifications.get(id), macroGroups);
      }
    }
    return new SectorAllocationDto(summary.currency, allocation.rows(), allocation.denominator, allocation.coverage(),
        data.reportInfo(positions, classifications, untilDate));
  }

  private record RowKey(ReportRowType type, EconomicSector sector, SectorMacroGroup macroGroup) {
    private static RowKey of(EconomicSector sector, boolean macroGroups) {
      return switch (sector) {
      case NON_EQUITY -> new RowKey(ReportRowType.NON_EQUITY, sector, null);
      case UNCLASSIFIED -> new RowKey(ReportRowType.UNCLASSIFIED, sector, null);
      case SOVEREIGN -> new RowKey(ReportRowType.SECTOR, sector, null);
      default -> macroGroups ? new RowKey(ReportRowType.MACRO_GROUP, null, sector.macroGroup())
          : new RowKey(ReportRowType.SECTOR, sector, null);
      };
    }
  }

  /** One accumulator per request. Gross coverage is measured before combining contributions in a row. */
  private static class Allocation {
    private final Map<RowKey, List<ContributionDto>> contributions = new TreeMap<>(Comparator.comparing(RowKey::type)
        .thenComparing(RowKey::sector, Comparator.nullsLast(Comparator.naturalOrder()))
        .thenComparing(RowKey::macroGroup, Comparator.nullsLast(Comparator.naturalOrder())));
    private double denominator;
    private double economic;
    private double canonical;
    private double categoryEstimate;
    private double sovereign;
    private double nonEquity;
    private double unclassified;

    private void add(SecurityPositionSummary position, Classification classification, boolean macroGroups) {
      var security = position.getSecurity();
      double value = position.accountValueSecurityMC;
      denominator += value;
      if (security.getId() < 0) {
        addBalance(ReportRowType.CASH, position, value, null);
      } else if (security.isMarginInstrument()) {
        addBalance(ReportRowType.OUTSIDE_CLASSIFICATION, position, value, null);
      } else {
        double exposure = value * security.getLeverageFactor();
        var profile = classification.profile();
        classification.bySector().forEach((sector, weight) -> {
          double amount = exposure * weight;
          if (amount != 0) {
            contributions.computeIfAbsent(RowKey.of(sector, macroGroups), _ -> new ArrayList<>())
                .add(new ContributionDto(security.getId(), security.getName(), value, security.getLeverageFactor(),
                    sector, weight, amount, profile));
            addCoverage(sector, profile.sectorAssignment(), Math.abs(amount));
          }
        });
        if (value != exposure) {
          addBalance(ReportRowType.LEVERAGE_RESIDUAL, position, value - exposure, profile);
        }
      }
    }

    private void addBalance(ReportRowType type, SecurityPositionSummary position, double amount, ProfileDto profile) {
      var security = position.getSecurity();
      contributions.computeIfAbsent(new RowKey(type, null, null), _ -> new ArrayList<>())
          .add(new ContributionDto(security.getId(), security.getName(), position.accountValueSecurityMC,
              type == ReportRowType.LEVERAGE_RESIDUAL ? security.getLeverageFactor() : 1.0, null, null, amount,
              profile));
    }

    private void addCoverage(EconomicSector sector, SectorAssignment assignment, double gross) {
      switch (sector) {
      case SOVEREIGN -> sovereign += gross;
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
      double gross = economic + sovereign + nonEquity + unclassified;
      return new CoverageDto(percentage(economic, gross), percentage(canonical, economic),
          percentage(categoryEstimate, economic), percentage(nonEquity, gross), percentage(unclassified, gross));
    }

    private List<RowDto> rows() {
      return contributions.entrySet().stream().map(entry -> {
        var key = entry.getKey();
        double amount = entry.getValue().stream().mapToDouble(ContributionDto::amount).sum();
        return new RowDto(key.type(), key.sector(), key.macroGroup(), amount, percentage(amount, denominator),
            entry.getValue());
      }).toList();
    }

    private static Double percentage(double amount, double total) {
      return total > 0 ? amount * 100.0 / total : null;
    }
  }
}
