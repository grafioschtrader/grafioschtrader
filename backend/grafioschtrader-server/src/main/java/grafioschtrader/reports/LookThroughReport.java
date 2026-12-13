package grafioschtrader.reports;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.Security;
import grafioschtrader.reportviews.securityaccount.CountryAllocationDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto;
import grafioschtrader.reportviews.securityaccount.LookThroughOverlapDto;
import grafioschtrader.reportviews.securityaccount.SecurityPositionGrandSummary;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.sector.CountryAllocationCalculator;
import grafioschtrader.sector.FundOverlapCalculator;
import grafioschtrader.sector.FundOverlapCalculator.OverlapFund;
import grafioschtrader.sector.LookThroughCalculator;
import grafioschtrader.sector.LookThroughDataService;
import grafioschtrader.sector.SectorReportDataService;
import grafioschtrader.service.InstrumentLogoService;
import grafioschtrader.types.SpecialInvestmentInstruments;

/**
 * Looks through the positions of a tenant or portfolio to the equity issues they hold, with the valuation of the sector
 * allocation: the same positions, cutoff exchange rates and unrounded account values. The latest published composition
 * serves every valuation date.
 */
@Service
public class LookThroughReport {
  private static final Logger log = LoggerFactory.getLogger(LookThroughReport.class);

  private final SecurityGroupByAssetclassWithCashReport valuation;
  private final LookThroughDataService data;
  private final SectorReportDataService sectorData;
  private final InstrumentLogoService logos;

  public LookThroughReport(SecurityGroupByAssetclassWithCashReport valuation, LookThroughDataService data,
      SectorReportDataService sectorData, InstrumentLogoService logos) {
    this.valuation = valuation;
    this.data = data;
    this.sectorData = sectorData;
    this.logos = logos;
  }

  /**
   * Calculates the company look-through. Securities and cash are always valued together, so the cash option changes
   * only the cash row, the denominator and the figures derived from it.
   *
   * @param idPortfolio           portfolio of the active tenant, null for all its portfolios
   * @param includeClosedPosition include closed positions in the underlying valuation
   * @param untilDate             valuation date
   * @param includeCash           include cash account balances in the rows and denominator
   * @return company rows, fund headers, closing rows and concentration figures
   * @throws Exception if the underlying position report fails
   */
  @Transactional(readOnly = true)
  public LookThroughDto getLookThrough(Integer idPortfolio, boolean includeClosedPosition, LocalDate untilDate,
      boolean includeCash) throws Exception {
    var summary = summary(idPortfolio, includeClosedPosition, untilDate);
    var positions = positions(summary);
    var input = data.load(positions);
    var info = sectorData.reportInfo(positions, input.classifications(), untilDate);
    var result = LookThroughCalculator.calculate(summary.currency, input.positions(), input.issues(), includeCash,
        isin -> logos.resolve(null, isin, null, null, SpecialInvestmentInstruments.DIRECT_INVESTMENT), info);
    double difference = LookThroughCalculator.summedRows(result) - result.denominator();
    if (Math.abs(difference) > 1e-6 * Math.max(1.0, Math.abs(result.denominator()))) {
      log.warn("Look-through rows differ from the denominator {} by {}", result.denominator(), difference);
    }
    return result;
  }

  /**
   * Splits the positions into the countries of the equity issues they hold, with the issuer country of direct bonds.
   *
   * @param idPortfolio           portfolio of the active tenant, null for all its portfolios
   * @param includeClosedPosition include closed positions in the underlying valuation
   * @param untilDate             valuation date
   * @param includeCash           the cash accounts are part of the denominator
   * @return the country rows and the rows closing them on the denominator
   * @throws Exception if the underlying position report fails
   */
  @Transactional(readOnly = true)
  public CountryAllocationDto getCountries(Integer idPortfolio, boolean includeClosedPosition, LocalDate untilDate,
      boolean includeCash) throws Exception {
    var summary = summary(idPortfolio, includeClosedPosition, untilDate);
    var positions = positions(summary);
    var input = data.load(positions);
    var info = sectorData.reportInfo(positions, input.classifications(), untilDate);
    var result = CountryAllocationCalculator.calculate(summary.currency, input.positions(), input.issues(),
        includeCash, info);
    double difference = CountryAllocationCalculator.summedRows(result) - result.denominator();
    if (Math.abs(difference) > 1e-6 * Math.max(1.0, Math.abs(result.denominator()))) {
      log.warn("Country rows differ from the denominator {} by {}", result.denominator(), difference);
    }
    return result;
  }

  /**
   * Compares the compositions of the held funds pairwise, before the leverage of the held products. A direct bond is
   * no fund, even when it carries a profile, and takes no part.
   *
   * @param idPortfolio           portfolio of the active tenant, null for all its portfolios
   * @param includeClosedPosition include closed positions in the underlying valuation
   * @param untilDate             valuation date that decides which funds are held
   * @return the held funds with a published profile and one cell per pair
   * @throws Exception if the underlying position report fails
   */
  @Transactional(readOnly = true)
  public LookThroughOverlapDto getOverlap(Integer idPortfolio, boolean includeClosedPosition, LocalDate untilDate)
      throws Exception {
    var positions = positions(summary(idPortfolio, includeClosedPosition, untilDate));
    Set<Integer> directBonds = positions.stream().map(SecurityPositionSummary::getSecurity)
        .filter(Security::isBondDirectInvestment).map(Security::getId).collect(Collectors.toSet());
    var input = data.load(positions);
    var funds = LookThroughDataService.heldFunds(input.positions()).stream()
        .filter(p -> !directBonds.contains(p.idSecuritycurrency()))
        .map(p -> new OverlapFund(p.idSecuritycurrency(), p.name(), p.composition())).toList();
    return FundOverlapCalculator.calculate(funds, input.issues());
  }

  private SecurityPositionGrandSummary summary(Integer idPortfolio, boolean includeClosedPosition,
      LocalDate untilDate) throws Exception {
    return idPortfolio == null ? valuation.getSecurityPositionGrandSummaryIdTenant(includeClosedPosition, untilDate)
        : valuation.getSecurityPositionGrandSummaryIdPortfolio(idPortfolio, includeClosedPosition, untilDate);
  }

  private static List<SecurityPositionSummary> positions(SecurityPositionGrandSummary summary) {
    return summary.securityPositionGroupSummaryList.stream()
        .flatMap(group -> group.securityPositionSummaryList.stream()).toList();
  }
}
