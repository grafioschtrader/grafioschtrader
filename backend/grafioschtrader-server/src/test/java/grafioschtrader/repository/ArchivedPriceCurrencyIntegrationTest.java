package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.rest.GTIntegrationTestContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Merging the archived prices after the connector of a security in US dollars was changed, against
 * {@code grafioschtrader_t} and its stored EUR/USD rates.
 */
@GTIntegrationTestContext
@Transactional
class ArchivedPriceCurrencyIntegrationTest {

  @Autowired
  private SecurityJpaRepositoryImpl securities;
  @Autowired
  private JdbcTemplate jdbc;
  @PersistenceContext
  private EntityManager em;

  private int id;
  private LocalDate holiday;

  @BeforeEach
  void prices() {
    id = jdbc.queryForObject("""
        SELECT MIN(s.id_securitycurrency) FROM security s WHERE s.currency = 'USD'
          AND s.id_link_securitycurrency IS NULL AND s.id_tenant_private IS NULL AND s.isin IS NOT NULL
          AND NOT EXISTS (SELECT 1 FROM securitysplit p WHERE p.id_securitycurrency = s.id_securitycurrency)
          AND NOT EXISTS (SELECT 1 FROM stockexchange e WHERE e.id_index_upd_calendar = s.id_securitycurrency)""",
        Integer.class);
    jdbc.update("DELETE FROM historyquote WHERE id_securitycurrency = ?", id);
    jdbc.update("DELETE FROM historyquote_legacy WHERE id_securitycurrency = ?", id);
    // The new connector delivers prices in dollars for all but the last day, a holiday in New York
    jdbc.update("""
        INSERT INTO historyquote (id_securitycurrency, date, close, create_type)
        SELECT ?, h.date, 200 + DAYOFMONTH(h.date), 0 FROM historyquote h
        JOIN currencypair c ON c.id_securitycurrency = h.id_securitycurrency
        WHERE c.from_currency = 'EUR' AND c.to_currency = 'USD' ORDER BY h.date DESC LIMIT 300""", id);
    holiday = jdbc.queryForObject("SELECT MAX(date) FROM historyquote WHERE id_securitycurrency = ?", LocalDate.class,
        id);
  }

  @Test
  @DisplayName("Archived prices in euro are kept in the archive and not merged into those in dollars")
  void otherCurrency() {
    archive("h.close / e.close");
    securities.supplementFromShadow(id);
    assertThat(mergedPrices()).isZero();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM historyquote_legacy WHERE id_securitycurrency = ?",
        Integer.class, id)).isEqualTo(300);
  }

  @Test
  @DisplayName("Archived prices in the currency of the security still fill the day the connector does not cover")
  void sameCurrency() {
    archive("h.close");
    securities.supplementFromShadow(id);
    assertThat(mergedPrices()).isEqualTo(1);
  }

  /** Archives all days with the given price and takes the last one away from the live prices. */
  private void archive(String close) {
    assertThat(jdbc.update("""
        INSERT INTO historyquote_legacy (id_securitycurrency, transfer_date, date, close, create_type)
        SELECT h.id_securitycurrency, CURDATE(), h.date, %s, 0 FROM historyquote h
        JOIN historyquote e ON e.date = h.date
        JOIN currencypair c ON c.id_securitycurrency = e.id_securitycurrency
        WHERE h.id_securitycurrency = ? AND c.from_currency = 'EUR' AND c.to_currency = 'USD'""".formatted(close), id))
            .isEqualTo(300);
    jdbc.update("DELETE FROM historyquote WHERE id_securitycurrency = ? AND date = ?", id, holiday);
    em.clear();
  }

  private int mergedPrices() {
    em.flush();
    return jdbc.queryForObject("SELECT COUNT(*) FROM historyquote WHERE id_securitycurrency = ? AND date = ?",
        Integer.class, id, holiday);
  }
}
