package grafioschtrader.reports;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.CountryMarketClass;
import grafioschtrader.reportviews.securityaccount.BondStructureDto;
import grafioschtrader.reportviews.securityaccount.CommodityStructureDto;
import grafioschtrader.reportviews.securityaccount.CountryAllocationDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto;
import grafioschtrader.reportviews.securityaccount.LookThroughOverlapDto;
import grafioschtrader.reportviews.securityaccount.SecurityPositionGrandSummary;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.repository.CountryMarketClassJpaRepository;
import grafioschtrader.sector.BondStructureCalculator;
import grafioschtrader.sector.CommodityStructureCalculator;
import grafioschtrader.sector.CommodityStructureCalculator.CommodityPosition;
import grafioschtrader.sector.CountryAllocationCalculator;
import grafioschtrader.sector.FundOverlapCalculator;
import grafioschtrader.sector.FundOverlapCalculator.OverlapFund;
import grafioschtrader.sector.LookThroughCalculator;
import grafioschtrader.sector.LookThroughDataService;
import grafioschtrader.sector.SectorReportDataService;
import grafioschtrader.service.InstrumentLogoService;
import grafioschtrader.types.AssetclassType;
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
  private final CountryMarketClassJpaRepository marketClasses;
  private final InstrumentLogoService logos;

  public LookThroughReport(SecurityGroupByAssetclassWithCashReport valuation, LookThroughDataService data,
      SectorReportDataService sectorData, InstrumentLogoService logos, CountryMarketClassJpaRepository marketClasses) {
    this.marketClasses = marketClasses;
    this.valuation = valuation;
    this.data = data;
    this.sectorData = sectorData;
    this.logos = logos;
  }

  /**
   * Calculates the company look-through. Securities and cash are always valued together, so the cash option changes
   * only the cash row, the denominator and the figures derived from it.
   *
   * @param idPortfolio portfolio of the active tenant, null for all its portfolios
   * @param untilDate   valuation date
   * @param includeCash include cash account balances in the rows and denominator
   * @return company rows, fund headers, closing rows and concentration figures
   * @throws Exception if the underlying position report fails
   */
  @Transactional(readOnly = true)
  public LookThroughDto getLookThrough(Integer idPortfolio, LocalDate untilDate, boolean includeCash) throws Exception {
    var summary = summary(idPortfolio, untilDate);
    var positions = positions(summary);
    var input = data.load(positions, true);
    var info = sectorData.reportInfo(positions, input.classifications(), untilDate);
    var result = LookThroughCalculator.calculate(summary.currency, input.positions(), input.issues(), includeCash,
        isin -> logos.resolve(null, isin, null, null, SpecialInvestmentInstruments.DIRECT_INVESTMENT), info);
    double tolerance = 1e-6 * Math.max(1.0, Math.abs(result.denominator()));
    double difference = LookThroughCalculator.summedRows(result) - result.denominator();
    if (Math.abs(difference) > tolerance) {
      log.warn("Look-through rows differ from the denominator {} by {}", result.denominator(), difference);
    }
    double totalDifference = LookThroughCalculator.summedTotalRows(result) - result.denominator();
    if (Math.abs(totalDifference) > tolerance) {
      log.warn("Look-through total rows differ from the denominator {} by {}", result.denominator(), totalDifference);
    }
    return result;
  }

  /**
   * Groups direct and indirect equity and bond exposures by reporting asset class and issuer country.
   *
   * @param idPortfolio portfolio of the active tenant, null for all its portfolios
   * @param untilDate   valuation date
   * @param includeCash the cash accounts are part of the denominator
   * @return the country rows and the rows closing them on the denominator
   * @throws Exception if the underlying position report fails
   */
  @Transactional(readOnly = true)
  public CountryAllocationDto getCountries(Integer idPortfolio, LocalDate untilDate, boolean includeCash)
      throws Exception {
    var summary = summary(idPortfolio, untilDate);
    var positions = positions(summary);
    var input = data.load(positions, true);
    var info = sectorData.reportInfo(positions, input.classifications(), untilDate);
    var classes = marketClasses.findAll().stream()
        .collect(Collectors.toMap(CountryMarketClass::getCountryCode, CountryMarketClass::getMarketClass));
    var result = CountryAllocationCalculator.calculate(summary.currency, input.positions(), input.issues(), classes,
        includeCash, info);
    double difference = CountryAllocationCalculator.summedRows(result) - result.denominator();
    if (Math.abs(difference) > 1e-6 * Math.max(1.0, Math.abs(result.denominator()))) {
      log.warn("Country rows differ from the denominator {} by {}", result.denominator(), difference);
    }
    return result;
  }

  /**
   * Regroups the fixed-income and convertible-bond classes of the look-through by bond issuer type and market class.
   *
   * @param idPortfolio portfolio of the active tenant, null for all its portfolios
   * @param untilDate   valuation date
   * @return bond structure rows, class totals and coverage figures
   * @throws Exception if the underlying position report fails
   */
  @Transactional(readOnly = true)
  public BondStructureDto getBondStructure(Integer idPortfolio, LocalDate untilDate) throws Exception {
    var lookThrough = getLookThrough(idPortfolio, untilDate, false);
    var classes = marketClasses.findAll().stream()
        .collect(Collectors.toMap(CountryMarketClass::getCountryCode, CountryMarketClass::getMarketClass));
    var result = BondStructureCalculator.calculate(lookThrough, classes);
    for (var total : result.assetclassTotals()) {
      double expected = lookThrough.assetclassTotals().stream()
          .filter(t -> t.assetclassType() == total.assetclassType())
          .mapToDouble(LookThroughDto.AssetclassTotalDto::amount).findFirst().orElse(0.0);
      double actual = BondStructureCalculator.summedClassRows(result, total.assetclassType());
      double difference = actual - expected;
      if (Math.abs(difference) > 1e-6 * Math.max(1.0, Math.abs(expected))) {
        log.warn("Bond structure rows for {} differ from the look-through class total {} by {}", total.assetclassType(),
            expected, difference);
      }
    }
    return result;
  }

  /**
   * Breaks down the open {@link AssetclassType#COMMODITIES} positions of the tenant or portfolio by commodity group
   * and, unless {@code groupOnly} is true, individual commodity type.
   *
   * @param idPortfolio portfolio of the active tenant, null for all its portfolios
   * @param untilDate   valuation date
   * @param groupOnly   true to aggregate individual commodities to their economic commodity group
   * @return commodity structure rows, group totals and gross coverage figures
   * @throws Exception if the underlying position report fails
   */
  @Transactional(readOnly = true)
  public CommodityStructureDto getCommodityStructure(Integer idPortfolio, LocalDate untilDate, boolean groupOnly)
      throws Exception {
    var summary = summary(idPortfolio, untilDate);
    var commodityPositions = positions(summary).stream().filter(p -> p.getSecurity().getId() > 0
        && p.getSecurity().getAssetClass().getCategoryType() == AssetclassType.COMMODITIES).toList();
    var classifications = sectorData.load(commodityPositions);
    var info = sectorData.reportInfo(commodityPositions, classifications, untilDate);
    List<CommodityPosition> inputs = commodityPositions.stream().map(p -> {
      var security = p.getSecurity();
      boolean outside = SectorReportDataService.outsideClassification(security);
      var classification = classifications.get(security.getId());
      return new CommodityPosition(security.getId(), security.getName(), p.accountValueSecurityMC,
          security.getLeverageFactor(),
          outside ? p.accountValueSecurityMC : SectorReportDataService.positionExposure(p), outside,
          classification == null ? java.util.Map.of() : classification.commodityWeights());
    }).toList();
    var result = CommodityStructureCalculator.calculate(summary.currency, inputs, groupOnly, info);
    double difference = CommodityStructureCalculator.summedRows(result) - result.denominator();
    if (Math.abs(difference) > 1e-6 * Math.max(1.0, Math.abs(result.denominator()))) {
      log.warn("Commodity structure rows differ from the denominator {} by {}", result.denominator(), difference);
    }
    return result;
  }

  /**
   * Compares the compositions of the held funds pairwise, before the leverage of the held products. A direct bond is no
   * fund, even when it carries a profile, and takes no part.
   *
   * @param idPortfolio portfolio of the active tenant, null for all its portfolios
   * @param untilDate   valuation date that decides which funds are held
   * @return the held funds with a published profile and one cell per pair
   * @throws Exception if the underlying position report fails
   */
  @Transactional(readOnly = true)
  public LookThroughOverlapDto getOverlap(Integer idPortfolio, LocalDate untilDate) throws Exception {
    var positions = positions(summary(idPortfolio, untilDate));
    var input = data.load(positions, false);
    var funds = LookThroughDataService.heldFunds(input.positions()).stream()
        .map(p -> new OverlapFund(p.idSecuritycurrency(), p.name(), p.composition())).toList();
    return FundOverlapCalculator.calculate(funds, input.issues())
        .withProductLinks(SectorReportDataService.productLinks(positions));
  }

  /** A position closed at the valuation date has neither value nor exposure, so closed positions are not requested. */
  private SecurityPositionGrandSummary summary(Integer idPortfolio, LocalDate untilDate) throws Exception {
    return idPortfolio == null ? valuation.getSecurityPositionGrandSummaryIdTenant(false, untilDate)
        : valuation.getSecurityPositionGrandSummaryIdPortfolio(idPortfolio, false, untilDate);
  }

  private static List<SecurityPositionSummary> positions(SecurityPositionGrandSummary summary) {
    return summary.securityPositionGroupSummaryList.stream()
        .flatMap(group -> group.securityPositionSummaryList.stream()).toList();
  }
}
