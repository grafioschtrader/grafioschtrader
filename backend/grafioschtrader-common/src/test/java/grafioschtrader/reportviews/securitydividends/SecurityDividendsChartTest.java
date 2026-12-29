package grafioschtrader.reportviews.securitydividends;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class SecurityDividendsChartTest {

  @Test
  @DisplayName("Annual breakdown nets payments per instrument id before rounding, even for identical names")
  void netsDistributionsBySecurityAndYear() {
    SecurityDividendsChart chart = new SecurityDividendsChart("CHF", 2);
    Assetclass assetclass = new Assetclass();
    assetclass.setIdAssetClass(7);
    Security first = security(10, assetclass);
    Security second = security(11, assetclass);
    chart.addSecurityIncome(2025, first, 80.004, 20);
    chart.addSecurityIncome(2025, second, 10.004, 2);
    chart.addSecurityIncome(2025, first, -5, -1);
    chart.addSecurityIncome(2026, first, 40, 10);

    JsonMapper mapper = JsonMapper.builder().build();
    JsonNode years = mapper.valueToTree(chart.getIncomeAssetclasses());
    JsonNode group = years.get(0);
    assertEquals(2025, group.get("year").asInt());
    assertEquals(7, group.get("idAssetClass").asInt());
    assertEquals(85.01, group.get("netMC").asDouble());
    assertEquals(21, group.get("taxMC").asDouble());
    JsonNode securities = group.get("securities");
    assertEquals(2, securities.size());
    assertEquals(10, securities.get(0).get("idSecuritycurrency").asInt());
    assertEquals(75.004, securities.get(0).get("netMC").asDouble(), 1e-10);
    assertEquals(10.004, securities.get(1).get("netMC").asDouble());
    assertEquals(40, years.get(1).get("securities").get(0).get("netMC").asDouble());
  }

  private Security security(int id, Assetclass assetclass) {
    Security security = new Security();
    security.setIdSecuritycurrency(id);
    security.setName("Fund");
    security.setAssetClass(assetclass);
    return security;
  }
}
