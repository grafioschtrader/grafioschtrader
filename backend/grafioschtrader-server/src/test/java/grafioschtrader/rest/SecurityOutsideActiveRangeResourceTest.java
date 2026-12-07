package grafioschtrader.rest;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The view of securities traded or held outside their active range shows clients, nicknames, portfolios and accounts of
 * every main tenant, sends messages in the name of the administrator and moves the active range of a shared security,
 * so every endpoint must stay closed to anybody without the administrator role.
 */
class SecurityOutsideActiveRangeResourceTest extends BaseIntegrationTest {

  private static final String MAP = RequestGTMappings.SECURITY_OUTSIDE_ACTIVE_RANGE_MAP;

  @Test
  @DisplayName("Every endpoint refuses a user without the administrator role")
  void nonAdminIsRefused() {
    authenticatedClient(RestTestHelper.LIMIT1).get().uri(MAP).exchange().expectStatus().isForbidden();
    authenticatedClient(RestTestHelper.LIMIT1).get().uri(MAP + "/1").exchange().expectStatus().isForbidden();
    authenticatedClient(RestTestHelper.LIMIT1).get().uri(MAP + "/1/notice/1").exchange().expectStatus().isForbidden();
    authenticatedClient(RestTestHelper.ALLEDIT).post().uri(MAP + "/1/notice")
        .body(Map.of("idTenants", new int[] { 1 }, "note", "x")).exchange().expectStatus().isForbidden();
    authenticatedClient(RestTestHelper.LIMIT1).get().uri(MAP + "/1/activetoextension").exchange().expectStatus()
        .isForbidden();
    authenticatedClient(RestTestHelper.ALLEDIT).post().uri(MAP + "/1/activetoextension")
        .body(Map.of("activeToDate", "2020-01-02", "close", 100.0)).exchange().expectStatus().isForbidden();
  }

  @Test
  @DisplayName("The administrator reads the list of securities outside their active range")
  void adminReadsList() {
    authenticatedClient(RestTestHelper.ADMIN).get().uri(MAP).exchange().expectStatus().isOk();
  }
}
