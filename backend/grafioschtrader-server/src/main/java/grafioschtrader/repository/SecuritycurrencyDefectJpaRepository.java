package grafioschtrader.repository;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.SecuritycurrencyDefect;

/**
 * Repository of the stored instrument defects and of the queries that compute the other defects live.
 *
 * <p>
 * The visibility rules are the same in every query that takes them: a currency pair is always shown, a security only
 * while its {@code active_to_date} is not before today and when it is public or a private security of the given tenant.
 * An instrument in {@code bankrupt_security} is never shown. The optional instrument id narrows the result to one
 * instrument.
 * </p>
 */
public interface SecuritycurrencyDefectJpaRepository extends JpaRepository<SecuritycurrencyDefect, Integer> {

  /**
   * Records a defect unless the instrument already has one for this field; an existing row keeps its old value and
   * detection time. The detection time is the UTC time of the database. The persistence context is not cleared, so the
   * running transaction keeps the entities it has loaded.
   *
   * Named query: SecuritycurrencyDefect.recordDefect
   *
   * @param idSecuritycurrency the instrument
   * @param field              column name of the defective field, one of {@code DefectField}
   * @param oldValue           the value of the field before the defect, may be null
   * @param oldUrlExtend       URL extension of a removed connector, otherwise null
   */
  @Transactional
  @Modifying
  @Query(nativeQuery = true)
  void recordDefect(Integer idSecuritycurrency, String field, String oldValue, String oldUrlExtend);

  @Transactional
  @Modifying
  @Query(nativeQuery = true, value = """
      DELETE FROM securitycurrency_defect WHERE id_securitycurrency = ?1 AND field = ?2""")
  int deleteDefect(Integer idSecuritycurrency, String field);

  List<SecuritycurrencyDefect> findByIdSecuritycurrency(Integer idSecuritycurrency);

  /**
   * Stored defects of the visible instruments.
   *
   * Named query: SecuritycurrencyDefect.findVisibleStoredDefects
   *
   * @param today              today in UTC; a security whose active_to_date lies before it is left out
   * @param idTenant           tenant of the caller, whose private securities are visible
   * @param idSecuritycurrency optional instrument; null returns the defects of all visible instruments
   * @return the stored rows
   */
  @Query(nativeQuery = true)
  List<SecuritycurrencyDefect> findVisibleStoredDefects(LocalDate today, Integer idTenant, Integer idSecuritycurrency);

  /**
   * Connector fields of visible instruments whose retry counter has reached its limit. Each of the four comparisons
   * requires a limit greater than 0, so a limit of -1 (intraday without limit) or 0 reports nothing.
   *
   * Named query: SecuritycurrencyDefect.findRetryExhaustedDefects
   *
   * @param today              today in UTC
   * @param idTenant           tenant of the caller
   * @param idSecuritycurrency optional instrument; null for all visible instruments
   * @param maxHistory         limit of {@code retry_history_load}
   * @param maxIntra           limit of {@code retry_intra_load}
   * @param maxDividend        limit of {@code retry_dividend_load}
   * @param maxSplit           limit of {@code retry_split_load}
   * @return one row per instrument and exhausted field
   */
  @Query(nativeQuery = true)
  List<RetryExhaustedRow> findRetryExhaustedDefects(LocalDate today, Integer idTenant, Integer idSecuritycurrency,
      short maxHistory, short maxIntra, short maxDividend, short maxSplit);

  /**
   * Visible instruments whose history connector has delivered prices before but none since the cutoff day. Only a price
   * the connector delivered counts: the gap filling repeats the last close also after an empty answer. An instrument
   * without any delivered price is not reported. The correlated scalar subqueries with {@code FORCE INDEX} are
   * necessary, because MariaDB reads the whole table {@code historyquote} for the equivalent {@code NOT EXISTS}.
   *
   * Named query: SecuritycurrencyDefect.findStalePriceDefects
   *
   * @param today              today in UTC
   * @param idTenant           tenant of the caller
   * @param idSecuritycurrency optional instrument; null for all visible instruments
   * @param cutoff             a price of this day or later is fresh
   * @param cutoffIndex        the same for securities of an asset class with the instrument NON_INVESTABLE_INDICES,
   *                           which includes monthly series
   * @return one row per instrument with its history connector
   */
  @Query(nativeQuery = true)
  List<StalePriceRow> findStalePriceDefects(LocalDate today, Integer idTenant, Integer idSecuritycurrency,
      LocalDate cutoff, LocalDate cutoffIndex);

  /**
   * Price connector fields without a connector, of visible instruments that are quoted on the market. A derived
   * security is left out, because its prices are calculated from another instrument, and so is a security of an
   * exchange without market value, whose prices a user enters by period. The intraday field of a risk-free rate is left
   * out as well: such a rate is published once a day or month, so no connector could deliver it.
   *
   * Named query: SecuritycurrencyDefect.findMissingConnectorDefects
   *
   * @param today              today in UTC
   * @param idTenant           tenant of the caller
   * @param idSecuritycurrency optional instrument; null for all visible instruments
   * @return one row per instrument and empty field, id_connector_history or id_connector_intra
   */
  @Query(nativeQuery = true)
  List<MissingConnectorRow> findMissingConnectorDefects(LocalDate today, Integer idTenant, Integer idSecuritycurrency);

  /**
   * Visible securities with a distribution frequency that have no dividend connector. A security of an exchange without
   * market value is left out, because no provider knows it. Whether the kind of instrument can have a dividend
   * connector at all is left to {@link Security#canHaveDividendConnector()}.
   *
   * Named query: SecuritycurrencyDefect.findDistributingWithoutDividendConnector
   *
   * @param today              today in UTC; a security whose active_to_date lies before it is left out
   * @param idTenant           tenant of the caller, whose private securities are visible
   * @param idSecuritycurrency optional instrument; null for all visible instruments
   * @return the securities with their asset class
   */
  @Query
  List<Security> findDistributingWithoutDividendConnector(LocalDate today, Integer idTenant,
      Integer idSecuritycurrency);

  /**
   * Every distinct combination of instrument kind, connector field and connector id in use, over all instruments. The
   * caller checks each combination against the connectors of the instance and loads instruments only for the
   * combinations that fail.
   *
   * Named query: SecuritycurrencyDefect.findConnectorUsages
   *
   * @return distinct rows of dtype ('S' or 'C'), field column name and connector id
   */
  @Query(nativeQuery = true)
  List<ConnectorUsage> findConnectorUsages();

  /**
   * Visible instruments of one kind that use the given connector id in the given field.
   *
   * Named query: SecuritycurrencyDefect.findVisibleIdsByConnector
   *
   * @param today              today in UTC
   * @param idTenant           tenant of the caller
   * @param idSecuritycurrency optional instrument; null for all visible instruments
   * @param field              column name of the connector field
   * @param idConnector        the connector id
   * @param dtype              'S' for securities, 'C' for currency pairs
   * @return the instrument ids
   */
  @Query(nativeQuery = true)
  List<Integer> findVisibleIdsByConnector(LocalDate today, Integer idTenant, Integer idSecuritycurrency, String field,
      String idConnector, String dtype);

  /**
   * Loads securities and currency pairs by id in one query.
   *
   * @param ids the instrument ids
   * @return the instruments found
   */
  @Query("SELECT sc FROM Securitycurrency sc WHERE sc.idSecuritycurrency IN ?1")
  List<Securitycurrency<?>> findInstruments(List<Integer> ids);

  /**
   * Newest history quote a connector delivered, per instrument: not one the gap filling repeated, and none that was
   * calculated, imported or entered by a user.
   *
   * @param ids the instrument ids
   * @return rows of id_securitycurrency and the newest date
   */
  @Query(nativeQuery = true, value = """
      SELECT id_securitycurrency, MAX(date) FROM historyquote WHERE id_securitycurrency IN ?1 AND create_type = 0
      GROUP BY id_securitycurrency""")
  List<Object[]> findLastConnectorHistoryDates(List<Integer> ids);

  /**
   * How many active securities of an exchange each connector serves and for how many it works, i.e. without a failed
   * attempt.
   *
   * Named query: SecuritycurrencyDefect.findConnectorReliability
   *
   * @param idStockexchange the exchange
   * @param today           today in UTC; a security whose active_to_date lies before it is left out
   * @return one row per field and connector
   */
  @Query(nativeQuery = true)
  List<ConnectorReliability> findConnectorReliability(Integer idStockexchange, LocalDate today);

  /**
   * How many currency pairs each connector serves and for how many it works.
   *
   * Named query: SecuritycurrencyDefect.findCurrencypairConnectorReliability
   *
   * @return one row per price field and connector
   */
  @Query(nativeQuery = true)
  List<ConnectorReliability> findCurrencypairConnectorReliability();

  /** Number of securities or currency pairs a connector serves and works for. */
  interface ConnectorReliability {
    String getField();

    String getIdConnector();

    long getSecurities();

    long getWorking();
  }

  /** A connector field whose retry counter has reached its limit. */
  interface RetryExhaustedRow {
    Integer getIdSecuritycurrency();

    String getField();

    String getIdConnector();

    Short getRetryCount();
  }

  /** A price connector field that is empty. */
  interface MissingConnectorRow {
    Integer getIdSecuritycurrency();

    String getField();
  }

  /** An instrument whose history connector no longer delivers prices. */
  interface StalePriceRow {
    Integer getIdSecuritycurrency();

    String getIdConnector();
  }

  /** A combination of instrument kind, connector field and connector id that occurs in the database. */
  interface ConnectorUsage {
    String getDtype();

    String getField();

    String getIdConnector();
  }
}
