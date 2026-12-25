package grafioschtrader.mcp;

import org.springframework.jdbc.core.JdbcTemplate;

import grafiosch.GlobalParamKeyBaseDefault;
import grafiosch.entities.Globalparameters;
import grafioschtrader.GlobalParamKeyDefault;
import jakarta.persistence.EntityManagerFactory;

/**
 * Opens and closes the MCP server for a test class through the two global parameters, as an administrator does. The
 * rows are written with JDBC, so the second-level cache of {@link Globalparameters} is evicted afterwards; otherwise
 * the running server would keep answering with the old value.
 */
public final class McpTestSwitch {

  /**
   * The two parameters as a test class found them.
   *
   * @param use           the value of {@code gt.mcp.use}
   * @param publicBaseUrl the value of {@code g.public.base.url}
   */
  public record State(int use, String publicBaseUrl) {
  }

  private McpTestSwitch() {
  }

  /** Reads the present state, which a test class that runs before the browser tests hands back when it ends. */
  public static State current(JdbcTemplate jdbcTemplate) {
    return new State(
        jdbcTemplate.queryForObject("SELECT property_int FROM globalparameters WHERE property_name = ?", Integer.class,
            GlobalParamKeyDefault.GLOB_KEY_MCP_USE),
        jdbcTemplate.queryForObject("SELECT property_string FROM globalparameters WHERE property_name = ?",
            String.class, GlobalParamKeyBaseDefault.GLOB_KEY_PUBLIC_BASE_URL));
  }

  /** Puts back what {@link #current(JdbcTemplate)} has read. */
  public static void restore(JdbcTemplate jdbcTemplate, EntityManagerFactory emf, State state) {
    set(jdbcTemplate, emf, state.use(), state.publicBaseUrl());
  }

  /**
   * @param publicBaseUrl the public base URL to set, or null for {@code none}
   */
  public static void open(JdbcTemplate jdbcTemplate, EntityManagerFactory emf, String publicBaseUrl) {
    set(jdbcTemplate, emf, 1, publicBaseUrl);
  }

  /** Sets the state of a fresh installation: closed and without a public base URL. */
  public static void close(JdbcTemplate jdbcTemplate, EntityManagerFactory emf) {
    set(jdbcTemplate, emf, 0, null);
  }

  public static void set(JdbcTemplate jdbcTemplate, EntityManagerFactory emf, int use, String publicBaseUrl) {
    jdbcTemplate.update("UPDATE globalparameters SET property_int = ? WHERE property_name = ?", use,
        GlobalParamKeyDefault.GLOB_KEY_MCP_USE);
    jdbcTemplate.update("UPDATE globalparameters SET property_string = ? WHERE property_name = ?",
        publicBaseUrl == null ? "none" : publicBaseUrl, GlobalParamKeyBaseDefault.GLOB_KEY_PUBLIC_BASE_URL);
    emf.getCache().evict(Globalparameters.class);
  }
}
