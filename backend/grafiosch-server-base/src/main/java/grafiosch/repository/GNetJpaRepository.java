package grafiosch.repository;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import grafiosch.entities.GNet;
import grafiosch.rest.UpdateCreateJpaRepository;

/**
 * Repository for managing GTNet domain configurations. Provides CRUD operations plus specialized queries for:
 * <ul>
 * <li>Finding broadcast targets (domains with any data exchange configured)</li>
 * <li>Finding active price providers (for consumer-side queries)</li>
 * <li>Looking up domains by URL (for handshake processing)</li>
 * <li>Finding open suppliers for various data exchange types</li>
 * </ul>
 *
 * @see GNetJpaRepositoryCustom for complex operations like message submission
 */
public interface GNetJpaRepository
    extends JpaRepository<GNet, Integer>, GNetJpaRepositoryCustom, UpdateCreateJpaRepository<GNet> {

  /**
   * Finds a GTNet entry by its domain name.
   *
   * @param domainRemoteName the domain name to search for
   * @return the GTNet entry if found, or null if not found
   */
  GNet findByDomainRemoteName(String domainRemoteName);

  /**
   * Finds domains that have at least one GNetEntity accepting requests. Used to determine broadcast targets for
   * maintenance announcements and shutdown notices. Checks for acceptRequest > 0 (AC_OPEN=1 or AC_PUSH_OPEN=2).
   *
   * @return list of domains where at least one entity kind accepts requests
   */
  @Query("SELECT DISTINCT g FROM GNet g JOIN g.gnetEntities e WHERE e.acceptRequest > 0")
  List<GNet> findByAnyAcceptRequest();

  /**
   * Finds domains that have a LAST_PRICE entity with specific consumer usage and server state. Used to find active
   * price providers when this instance acts as a consumer.
   *
   * @param consumerUsage the priority level (0 = not used, higher = used with priority)
   * @param serverState   the required server state (typically SS_OPEN = 4)
   * @return list of domains matching the criteria for LAST_PRICE entity kind
   */
  @Query("SELECT DISTINCT g FROM GNet g JOIN g.gnetEntities e JOIN e.gnetConfigEntity c "
      + "WHERE e.entityKind = 0 AND c.consumerUsage = :consumerUsage AND e.serverState = :serverState")
  List<GNet> findByLastpriceConsumerUsageAndServerState(@Param("consumerUsage") byte consumerUsage,
      @Param("serverState") byte serverState);

  /**
   * Finds GTNet entries that have data exchange configured. Returns entries where at least one GNetEntity has a
   * GNetConfigEntity with exchange enabled. Used to determine which remote instances should be notified about this
   * server's online/offline status.
   *
   * @return list of GTNet entries with configured data exchange
   */
  @Query("SELECT DISTINCT g FROM GNet g JOIN g.gnetEntities e JOIN e.gnetConfigEntity c WHERE c.exchange = true OR c.consumerUsage > 0")
  List<GNet> findWithConfiguredExchange();

  /**
   * Finds push-open servers available for intraday price exchange. Returns domains where:
   * <ul>
   * <li>LAST_PRICE entity has acceptRequest = AC_PUSH_OPEN (2)</li>
   * <li>Server state is SS_OPEN (1)</li>
   * <li>Consumer usage priority > 0 (configured for use)</li>
   * <li>Server is online (serverOnline = SOS_ONLINE = 1)</li>
   * <li>Server is not busy</li>
   * </ul>
   * Results are ordered by consumerUsage ASC (lower value = higher priority).
   *
   * Named query: GNet.findPushOpenSuppliers
   *
   * @return list of push-open supplier domains ordered by priority
   */
  @Query(nativeQuery = true, name = "GNet.findPushOpenSuppliers")
  List<GNet> findPushOpenSuppliers();

  /**
   * Finds open servers available for intraday price exchange. Returns domains where:
   * <ul>
   * <li>LAST_PRICE entity has acceptRequest = AC_OPEN (1)</li>
   * <li>Server state is SS_OPEN (1)</li>
   * <li>Consumer usage priority > 0 (configured for use)</li>
   * <li>Server is online (serverOnline = SOS_ONLINE = 1)</li>
   * <li>Server is not busy</li>
   * </ul>
   * Results are ordered by consumerUsage ASC (lower value = higher priority).
   *
   * Named query: GNet.findOpenSuppliers
   *
   * @return list of open supplier domains ordered by priority
   */
  @Query(nativeQuery = true, name = "GNet.findOpenSuppliers")
  List<GNet> findOpenSuppliers();

  /**
   * Finds domains that have spreadCapability enabled and are online. Used to build the server list for sharing with
   * remote domains that have been granted access. Excludes the requesting server (by id) from the results.
   *
   * @param excludeId the GTNet ID to exclude (typically the requester's entry)
   * @return list of shareable GTNet entries
   */
  @Query("SELECT g FROM GNet g WHERE g.spreadCapability = true AND g.idGNet <> :excludeId")
  List<GNet> findShareableServers(@Param("excludeId") Integer excludeId);

  /**
   * Finds push-open servers available for historical price exchange. Returns domains where:
   * <ul>
   * <li>HISTORICAL_PRICES entity has acceptRequest = AC_PUSH_OPEN (2)</li>
   * <li>Server state is SS_OPEN (1)</li>
   * <li>Consumer usage priority > 0 (configured for use)</li>
   * <li>Server is online (serverOnline = SOS_ONLINE = 1)</li>
   * <li>Server is not busy</li>
   * </ul>
   * Results are ordered by consumerUsage ASC (lower value = higher priority).
   *
   * Named query: GNet.findHistoryquotePushOpenSuppliers
   *
   * @return list of push-open supplier domains for historyquotes ordered by priority
   */
  @Query(nativeQuery = true, name = "GNet.findHistoryquotePushOpenSuppliers")
  List<GNet> findHistoryquotePushOpenSuppliers();

  /**
   * Finds open servers available for historical price exchange. Returns domains where:
   * <ul>
   * <li>HISTORICAL_PRICES entity has acceptRequest = AC_OPEN (1)</li>
   * <li>Server state is SS_OPEN (1)</li>
   * <li>Consumer usage priority > 0 (configured for use)</li>
   * <li>Server is online (serverOnline = SOS_ONLINE = 1)</li>
   * <li>Server is not busy</li>
   * </ul>
   * Results are ordered by consumerUsage ASC (lower value = higher priority).
   *
   * Named query: GNet.findHistoryquoteOpenSuppliers
   *
   * @return list of open supplier domains for historyquotes ordered by priority
   */
  @Query(nativeQuery = true, name = "GNet.findHistoryquoteOpenSuppliers")
  List<GNet> findHistoryquoteOpenSuppliers();

  /**
   * Counts GTNet entries where at least one GNetEntity has acceptRequest > 0. Used to calculate TotalConnections
   * variable for EvalEx expressions in GNetMessageAnswer rules.
   *
   * @return count of GTNet entries with active data exchange capability
   */
  @Query("SELECT COUNT(DISTINCT g.idGNet) FROM GNet g JOIN g.gnetEntities e WHERE e.acceptRequest > 0")
  int countByAnyAcceptRequest();

  /**
   * Counts GTNet entries where LAST_PRICE entity has acceptRequest > 0. Used to calculate ConnectionsLastPrice variable
   * for EvalEx expressions in GNetMessageAnswer rules.
   *
   * @return count of GTNet entries accepting LAST_PRICE requests
   */
  @Query("SELECT COUNT(DISTINCT g.idGNet) FROM GNet g JOIN g.gnetEntities e WHERE e.entityKind = 0 AND e.acceptRequest > 0")
  int countByLastPriceAccepting();

  /**
   * Counts GTNet entries where HISTORICAL_PRICES entity has acceptRequest > 0. Used to calculate ConnectionsHistorical
   * variable for EvalEx expressions in GNetMessageAnswer rules.
   *
   * @return count of GTNet entries accepting HISTORICAL_PRICES requests
   */
  @Query("SELECT COUNT(DISTINCT g.idGNet) FROM GNet g JOIN g.gnetEntities e WHERE e.entityKind = 1 AND e.acceptRequest > 0")
  int countByHistoricalAccepting();

  /**
   * Counts GTNet entries where SECURITY_METADATA entity has acceptRequest > 0 and server is online. Used to determine
   * if the GTNet security lookup feature should be available.
   *
   * @return count of GTNet entries accepting SECURITY_METADATA requests and online
   */
  @Query("SELECT COUNT(DISTINCT g.idGNet) FROM GNet g JOIN g.gnetEntities e "
      + "WHERE e.entityKind = 2 AND e.acceptRequest > 0 AND g.serverOnline = 1")
  int countBySecurityMetadataAcceptingAndOnline();

  /**
   * Finds the peers that can be asked for data of an exchange kind at this moment. Returns domains where:
   * <ul>
   * <li>the entity of the kind has acceptRequest > 0 (AC_OPEN or AC_PUSH_OPEN)</li>
   * <li>the entity of the kind has serverState = 1 (SS_OPEN)</li>
   * <li>Server is online (serverOnline = SOS_ONLINE = 1), which also excludes SOS_OUT_OF_SERVICE</li>
   * <li>Server is not busy</li>
   * <li>Server is not inside one of its announced maintenance windows</li>
   * </ul>
   * Neither the grant nor the local priority is considered; that is left to the caller.
   *
   * @param entityKind the byte value of the exchange kind
   * @return list of domains accepting requests of this kind
   */
  @Query("SELECT DISTINCT g FROM GNet g JOIN g.gnetEntities e "
      + "WHERE e.entityKind = :entityKind AND e.acceptRequest > 0 AND e.serverState = 1 "
      + "AND g.serverOnline = 1 AND g.serverBusy = false "
      + "AND NOT EXISTS (SELECT 1 FROM GNetMaintenanceWindow w WHERE w.idGNet = g.idGNet "
      + "AND w.fromDateTime <= CURRENT_TIMESTAMP AND w.toDateTime >= CURRENT_TIMESTAMP)")
  List<GNet> findSuppliersByEntityKind(@Param("entityKind") byte entityKind);

  /**
   * Finds domains that accept SECURITY_METADATA requests, under the conditions of
   * {@link #findSuppliersByEntityKind(byte)}.
   *
   * @return list of domains accepting security metadata requests
   */
  default List<GNet> findSecurityMetadataSuppliers() {
    return findSuppliersByEntityKind((byte) 2);
  }

  /**
   * Finds the peers whose announced shutdown date has been reached, so that they can be taken out of service.
   * {@code GNetFutureMessageDeliveryTask} clears the date as it acts on it, so a peer is returned at most once.
   *
   * @param today the current date
   * @return the peers that are due to go out of service
   */
  List<GNet> findByCloseStartDateLessThanEqual(LocalDate today);

  /**
   * Checks whether at least one GTNet peer is configured to exchange data of the given entity kind. A peer counts as
   * configured when its GNetConfigEntity has {@code exchange = true} (bidirectional exchange enabled) or
   * {@code consumerUsage > 0} (remote used as a supplier). Used to decide whether the matching GTNet send/receive flags
   * should default to true when a new Security or Currencypair is created.
   *
   * @param entityKind the data kind to check (e.g. LAST_PRICE = 0, HISTORICAL_PRICES = 1)
   * @return true if any peer has exchange or consumer usage configured for that kind
   */
  @Query("SELECT CASE WHEN COUNT(g) > 0 THEN TRUE ELSE FALSE END FROM GNet g "
      + "JOIN g.gnetEntities e JOIN e.gnetConfigEntity c "
      + "WHERE e.entityKind = :entityKind AND (c.exchange = true OR c.consumerUsage > 0)")
  boolean existsExchangePeerByEntityKind(@Param("entityKind") byte entityKind);

}
