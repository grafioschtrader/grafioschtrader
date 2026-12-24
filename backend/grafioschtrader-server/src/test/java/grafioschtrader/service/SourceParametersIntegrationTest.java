package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.GlobalparameterListRegistry;
import grafiosch.entities.Globalparameters;
import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.connector.sector.SectorSources;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.SectorSource;
import jakarta.persistence.EntityManager;

/**
 * The administrator's selection of data sources: it takes effect at once, no selection stops every request instead of
 * falling back to the default, and a name that no source has is refused.
 */
@GTIntegrationTestContext
@Transactional
class SourceParametersIntegrationTest {

  private static final String SOURCES = GlobalParamKeyDefault.GLOB_KEY_SECTOR_SOURCES;

  @Autowired
  private GlobalparametersJpaRepository repository;
  @Autowired
  private GlobalparametersService parameters;
  @Autowired
  private SectorSources sources;
  @Autowired
  private EntityManager em;
  @Autowired
  private JdbcTemplate jdbc;

  @BeforeEach
  void administrator() {
    var user = new User();
    user.setLocaleStr("de-CH");
    user.setRoles(List.of(new Role(Role.ROLE_ADMIN)));
    var authentication = new UsernamePasswordAuthenticationToken("admin", null);
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  @AfterEach
  void logout() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Every source can be selected together, and the change applies without a restart")
  void allSources() throws Exception {
    String all = GlobalparameterListRegistry.getOptions(SOURCES).stream().map(option -> option.key)
        .collect(Collectors.joining(","));

    save(all);

    assertThat(jdbc.queryForObject("SELECT property_string FROM globalparameters WHERE property_name = ?", String.class,
        SOURCES)).isEqualTo(all);
    assertThat(sources.includes(SectorSource.GTNET)).isTrue();
    assertThat(sources.includes(SectorSource.EXTRA_ETF)).isTrue();
  }

  @Test
  @DisplayName("An empty selection disables every source, only a missing row uses the default")
  void emptyIsNotDefault() throws Exception {
    save("yahoo");
    assertThat(sources.includes(SectorSource.YAHOO)).isTrue();

    save("");
    assertThat(parameters.getSectorSources()).isEmpty();
    assertThat(sources.includes(SectorSource.YAHOO)).isFalse();

    repository.deleteById(SOURCES);
    em.flush();
    assertThat(parameters.getSectorSources()).as("L&G needs a decision").contains("YAHOO", "ISHARES", "SIX")
        .doesNotContain("LANDG");
  }

  @Test
  @DisplayName("Unknown, repeated and not selectable names are refused")
  void refusesOtherNames() {
    for (String value : new String[] { "yahu", "yahoo,yahoo", "yahoo,", "derived, yahoo", "manual" }) {
      assertThatThrownBy(() -> save(value)).as(value).isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("just_etf");
    }
  }

  private void save(String value) throws Exception {
    repository.saveOnlyAttributes(new Globalparameters(SOURCES).setPropertyString(value));
    em.flush();
  }
}
