package grafioschtrader.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.rest.UpdateCreateJpaRepository;
import grafioschtrader.entities.GenericConnectorDef;

/**
 * Repository for managing generic feed connector definitions. All active connectors are loaded at startup to create
 * GenericFeedConnector instances that register as Spring beans.
 */
public interface GenericConnectorDefJpaRepository
    extends GenericConnectorDefJpaRepositoryCustom, UpdateCreateJpaRepository<GenericConnectorDef> {

  List<GenericConnectorDef> findByActivatedTrue();

  Optional<GenericConnectorDef> findByShortId(String shortId);

  /**
   * Finds the connectors, activated or not, whose prices must not be sent over GTNet.
   */
  List<GenericConnectorDef> findByGtNetSendAllowedFalse();

  /**
   * Finds the activated connectors in one state of the exchange of definitions over GTNet.
   *
   * @param gtNetDefState value of a {@link grafioschtrader.types.GTNetDefinitionState}
   */
  @Query("SELECT g FROM GenericConnectorDef g WHERE g.gtNetDefState = ?1 AND g.activated = true")
  List<GenericConnectorDef> findActivatedByGtNetDefState(byte gtNetDefState);

  /**
   * Counts the active instruments whose history is no longer loaded through the connector after too many failures.
   *
   * @param idConnector the full connector ID, such as "gt.datafeed.myconnector"
   * @param maxRetry    the number of failures after which loading stops
   * @param today       a security that ended before this day does not count
   */
  @Query(value = """
      SELECT COUNT(*) FROM securitycurrency sc LEFT JOIN security s ON s.id_securitycurrency = sc.id_securitycurrency
      WHERE sc.id_connector_history = ?1 AND sc.retry_history_load >= ?2
        AND (s.id_securitycurrency IS NULL OR s.active_to_date >= ?3)""", nativeQuery = true)
  long countExhaustedHistory(String idConnector, short maxRetry, LocalDate today);

  /** Counts as {@link #countExhaustedHistory} does, for the last price. */
  @Query(value = """
      SELECT COUNT(*) FROM securitycurrency sc LEFT JOIN security s ON s.id_securitycurrency = sc.id_securitycurrency
      WHERE sc.id_connector_intra = ?1 AND sc.retry_intra_load >= ?2
        AND (s.id_securitycurrency IS NULL OR s.active_to_date >= ?3)""", nativeQuery = true)
  long countExhaustedIntra(String idConnector, short maxRetry, LocalDate today);

  /**
   * Returns the URL extensions the instruments use with the connector, one row per instrument. The extension of a feed
   * that uses another connector is null.
   *
   * @param idConnector the full connector ID, such as "gt.datafeed.myconnector"
   */
  @Query(value = """
      SELECT IF(id_connector_history = ?1, url_history_extend, NULL) AS historyExtension,
        IF(id_connector_intra = ?1, url_intra_extend, NULL) AS intraExtension
      FROM securitycurrency WHERE id_connector_history = ?1 OR id_connector_intra = ?1""", nativeQuery = true)
  List<UrlExtensions> findUrlExtensions(String idConnector);

  /** The URL extensions of one instrument. */
  interface UrlExtensions {
    String getHistoryExtension();

    String getIntraExtension();
  }

  /**
   * Switches off sending over GTNet for every security and currency pair using the connector for its history or its
   * last price. The modification time is set, so the next exchange synchronisation withdraws the offer at the peers.
   *
   * @param idConnector the full connector ID, such as "gt.datafeed.myconnector"
   * @param now         the modification time of the exchange settings
   * @return the number of changed instruments
   */
  @Transactional
  @Modifying
  @Query(value = """
      UPDATE securitycurrency SET gt_net_historical_send = 0, gt_net_lastprice_send = 0, gt_net_last_modified_time = ?2
      WHERE (id_connector_history = ?1 OR id_connector_intra = ?1)
        AND (gt_net_historical_send = 1 OR gt_net_lastprice_send = 1)""", nativeQuery = true)
  int disableGtNetSend(String idConnector, LocalDateTime now);
}
