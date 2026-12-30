package grafioschtrader.rest;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;

/**
 * Builds the integration-test state required by Playwright specs 005 through 050.
 *
 * <p>
 * The suite deliberately stops before {@link PortfolioResourceTest}: integration-owned portfolios can reference trading
 * platform plans created by Playwright spec 045. The roundtrip runner continues with {@link ResourceTestSuite_25} after
 * the early Playwright phase.
 *
 * <p>
 * {@link SimulationContextResourceTest} follows {@link TenantResourceTest}: it needs nothing but the registered users
 * and builds the tenants it examines itself, so it is placed as early as its prerequisites allow.
 *
 * <p>
 * {@link SecurityOutsideActiveRangeResourceTest} needs only the promoted administrator and the users with a tenant.
 *
 * <p>
 * {@link ImportTransactionTemplateResourceTest} needs only the registered users; it works on its own template groups and
 * removes them.
 *
 * <p>
 * {@link GenericConnectorResourceTest} needs only the registered users; it creates and deletes its own definition.
 */
@Suite
@SelectClasses({ UserResourceTest.class, EntityLimitResourceTest.class, ImportTransactionPlatformResourceTest.class,
    ImportTransactionTemplateResourceTest.class, TenantResourceTest.class, SimulationContextResourceTest.class,
    TradingPlatformPlanResourceTest.class,
    StockexchangeResourceTest.class, TradingCalendarRuleSetResourceTest.class, AssetclassResourceTest.class,
    SecurityResourceTest.class, GenericConnectorResourceTest.class, GTNetExchangeAuthorizationTest.class,
    SecurityOutsideActiveRangeResourceTest.class })
public class ResourceTestSuite_1 {

}
