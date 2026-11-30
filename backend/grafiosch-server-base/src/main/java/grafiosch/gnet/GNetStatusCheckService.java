package grafiosch.gnet;

import java.time.LocalDateTime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetEntity;
import grafiosch.m2m.GNetMessageHelper;
import grafiosch.m2m.client.BaseDataClient;
import grafiosch.m2m.client.BaseDataClient.SendResult;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetMaintenanceWindowJpaRepository;
import grafiosch.repository.GlobalparametersJpaRepository;

/**
 * Single-peer GTNet status probe. Shared by the scheduled {@code GNetServerStatusCheckTask} and the
 * administrator-triggered {@code POST /gtnet/{idGNet}/checkstatus} REST endpoint.
 *
 * <p>
 * Two kinds of peer are skipped entirely rather than probed: one that has gone
 * {@link GNetServerOnlineStatusTypes#SOS_OUT_OF_SERVICE} after announcing its shutdown, because a successful ping would
 * reopen it and undo the retirement, and one inside an announced maintenance window, because a planned outage must not
 * be recorded as the peer having gone offline.
 *
 * <p>
 * A peer is considered {@link GNetServerOnlineStatusTypes#SOS_ONLINE} only when a ping round-trips successfully as a
 * valid GTNet protocol response. TCP reachability alone is not sufficient: a reverse proxy or DuckDNS placeholder page
 * can accept the connection and reply with an HTTP error while the GT application itself is down. Peers that cannot be
 * probed because the outbound handshake is incomplete ({@code gnetConfig.tokenRemote} is {@code null}) are marked
 * {@link GNetServerOnlineStatusTypes#SOS_UNKNOWN} rather than left at a stale status set by an inbound handshake
 * message.
 */
@Service
public class GNetStatusCheckService {

  private static final Logger log = LoggerFactory.getLogger(GNetStatusCheckService.class);

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private BaseDataClient baseDataClient;

  @Autowired
  private GNetMaintenanceWindowJpaRepository gnetMaintenanceWindowJpaRepository;

  /**
   * Pings {@code peer} from the identity of {@code myGNet} and persists the resulting online and busy status, together
   * with the per-entity {@code serverState}. A delivered answer also updates what the peer publishes about itself (time
   * zone, spread capability, daily request limit, entity kinds) through {@link GNetPublishedStateSync}, so a peer that
   * is only ever pinged does not keep stale metadata.
   *
   * <p>
   * Status decision:
   * <ul>
   * <li>{@link SendResult#isDelivered()} true &rarr; {@link GNetServerOnlineStatusTypes#SOS_ONLINE}</li>
   * <li>{@link SendResult#isDelivered()} false &rarr; {@link GNetServerOnlineStatusTypes#SOS_OFFLINE} (covers both
   * network-unreachable and HTTP-error responses from a proxy)</li>
   * <li>Thrown exception when the previous status was ONLINE &rarr; SOS_OFFLINE</li>
   * </ul>
   *
   * @param peer    the remote peer to probe; must have a completed outbound handshake ({@code gnetConfig.tokenRemote}
   *                not null)
   * @param myGNet the local GTNet entry used as the sender identity
   * @return the (possibly updated and saved) peer entity
   */
  @Transactional
  public GNet checkAndUpdatePeer(GNet peer, GNet myGNet) {
    if (peer.isOutOfService()) {
      // The operator announced the end of this instance and the announced date has passed. Pinging it would be
      // pointless, and a successful ping would put the peer back to SS_OPEN and undo the retirement.
      return peer;
    }
    if (isUnderMaintenance(peer)) {
      // Inside an announced window the peer is deliberately not contacted. Leaving its status untouched also keeps a
      // planned outage from being recorded as the peer having gone offline.
      return peer;
    }
    GNetServerOnlineStatusTypes previousStatus = peer.getServerOnline();

    try {
      SendResult result = GNetMessageHelper.sendPingWithStatus(baseDataClient, myGNet, peer,
          globalparametersJpaRepository);

      boolean delivered = result.isDelivered();
      GNetServerOnlineStatusTypes newStatus = GNetServerOnlineStatusTypes.fromReachable(delivered);
      peer.setServerOnline(newStatus);

      boolean publishedChanged = false;
      if (delivered) {
        peer.setServerBusy(result.serverBusy());
        // The answer carries what the peer publishes about itself, as every envelope does. Applied before the entity
        // state below, so the state this check derives from reachability and busy still decides serverState.
        publishedChanged = GNetPublishedStateSync.apply(peer, result.response().sourceGNet);
        log.debug("Peer {} is online (busy={})", peer.getDomainRemoteName(), peer.isServerBusy());
      } else {
        peer.setServerBusy(false);
        if (result.httpError()) {
          log.info("Peer {} marked offline: HTTP {}", peer.getDomainRemoteName(), result.httpStatusCode());
        } else {
          log.debug("Peer {} is offline (unreachable)", peer.getDomainRemoteName());
        }
      }

      GNetServerStateTypes entityState = determineEntityState(delivered, peer.isServerBusy());
      boolean stateChanged = updateEntityStates(peer, entityState);

      if (previousStatus != newStatus || stateChanged || publishedChanged) {
        gnetJpaRepository.save(peer);
      }
      return peer;
    } catch (Exception e) {
      log.warn("Error checking status for peer {}: {}", peer.getDomainRemoteName(), e.getMessage());
      if (previousStatus == GNetServerOnlineStatusTypes.SOS_ONLINE) {
        peer.setServerOnline(GNetServerOnlineStatusTypes.SOS_OFFLINE);
        peer.setServerBusy(false);
        updateEntityStates(peer, GNetServerStateTypes.SS_CLOSED);
        gnetJpaRepository.save(peer);
      }
      return peer;
    }
  }

  /**
   * Resets a peer's online status to {@link GNetServerOnlineStatusTypes#SOS_UNKNOWN} and closes all its GNetEntity
   * rows. Used when the outbound handshake is incomplete so a ping cannot be authenticated. Without this reset, a stale
   * {@code SOS_ONLINE} written by an inbound handshake envelope would persist indefinitely.
   *
   * @param peer the remote peer whose status we cannot verify
   * @return the (possibly updated and saved) peer entity
   */
  @Transactional
  public GNet markUnverifiable(GNet peer) {
    if (peer.isOutOfService()) {
      return peer;
    }
    boolean changed = false;
    if (peer.getServerOnline() != GNetServerOnlineStatusTypes.SOS_UNKNOWN) {
      peer.setServerOnline(GNetServerOnlineStatusTypes.SOS_UNKNOWN);
      changed = true;
    }
    if (peer.isServerBusy()) {
      peer.setServerBusy(false);
      changed = true;
    }
    changed |= updateEntityStates(peer, GNetServerStateTypes.SS_CLOSED);
    if (changed) {
      log.info("Peer {} has no outbound handshake token; resetting status to UNKNOWN", peer.getDomainRemoteName());
      gnetJpaRepository.save(peer);
    }
    return peer;
  }

  private GNetServerStateTypes determineEntityState(boolean serverReachable, boolean serverBusy) {
    if (serverReachable && !serverBusy) {
      return GNetServerStateTypes.SS_OPEN;
    }
    return GNetServerStateTypes.SS_CLOSED;
  }

  /**
   * Whether the peer is inside one of the maintenance windows it announced.
   *
   * @param peer the remote to test
   * @return true while a window of that peer is running
   */
  public boolean isUnderMaintenance(GNet peer) {
    return gnetMaintenanceWindowJpaRepository.findIdGNetInMaintenance(LocalDateTime.now()).contains(peer.getIdGNet());
  }

  private boolean updateEntityStates(GNet peer, GNetServerStateTypes newState) {
    boolean anyChanged = false;
    for (GNetEntity entity : peer.getGnetEntities()) {
      if (entity.getServerState() != newState) {
        entity.setServerState(newState);
        anyChanged = true;
      }
    }
    return anyChanged;
  }
}
