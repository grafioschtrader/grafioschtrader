package grafioschtrader.reports;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.Tenant;
import grafioschtrader.reportviews.DateTransactionCurrencypairMap;
import grafioschtrader.reportviews.securityaccount.SecurityPositionGrandSummary;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.sector.SectorReportDataService;
import grafioschtrader.types.SectorGroup;

/** Groups the whole position under its dominant sector. The resource creates one instance per request. */
public class SecurityGroupBySectorReport extends SecurityGroupByBaseReport<SectorGroup> {
  @Autowired
  private SectorReportDataService data;
  @Value("${gt.sector.dominant.min:0.5}")
  private double minimumShare;

  private final Map<Integer, SectorGroup> groups = new HashMap<>();

  public SecurityGroupBySectorReport() {
    super(null);
  }

  @Override
  protected SecurityPositionGrandSummary createGroupsAndCalcGrandTotal(Tenant tenant,
      List<SecurityPositionSummary> positions, DateTransactionCurrencypairMap currencyMap, Integer idPortfolio)
      throws Exception {
    var classifications = data.load(positions);
    for (var position : positions) {
      Integer id = position.getSecurity().getId();
      var classification = classifications.get(id);
      position.sectorGroup = classification == null ? SectorGroup.UNCLASSIFIED
          : SectorGroup.dominant(classification.bySector(), minimumShare);
      groups.put(id, position.sectorGroup);
    }
    var summary = super.createGroupsAndCalcGrandTotal(tenant, positions, currencyMap);
    summary.sectorInfo = data.reportInfo(positions, classifications, currencyMap.getUntilDate());
    return summary;
  }

  @Override
  protected SectorGroup getGroupValue(Security security) {
    return groups.get(security.getId());
  }

  @Override
  protected Map<String, Double> reportExchangeRates(List<SecurityPositionSummary> positions,
      DateTransactionCurrencypairMap currencyMap) {
    return cutoffExchangeRates(positions, currencyMap);
  }
}
