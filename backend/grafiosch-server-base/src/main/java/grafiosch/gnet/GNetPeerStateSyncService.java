package grafiosch.gnet;

import org.springframework.stereotype.Service;

import grafiosch.entities.GNet;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.repository.GNetJpaRepository;

/**
 * Persists peer online, busy, and published metadata updates observed on incoming envelopes and outbound responses.
 *
 * <p>
 * Shared between {@link GNetInboundMessageService} (incoming peer requests/announcements) and
 * {@link GNetPeerTransportService} (synchronous responses to outgoing sends) so both directions apply identical
 * retirement, online, busy, and {@link GNetPublishedStateSync} rules.
 * </p>
 */
@Service
public class GNetPeerStateSyncService {

  private final GNetJpaRepository gnetJpaRepository;

  public GNetPeerStateSyncService(GNetJpaRepository gnetJpaRepository) {
    this.gnetJpaRepository = gnetJpaRepository;
  }

  /**
   * Updates the local GTNet entry for a remote server based on the {@code sourceGNet} and flags in a received envelope.
   * Synchronizes online/busy status, time zone, capabilities, daily limit, and published entity settings.
   *
   * @param localRemoteEntry the local GTNet entry representing the remote server (to be updated)
   * @param envelope         the received message envelope containing {@code sourceGNet}
   */
  public void updateRemoteGNetFromEnvelope(GNet localRemoteEntry, MessageEnvelope envelope) {
    if (localRemoteEntry.isOutOfService()) {
      // The peer announced that it is gone and the date has passed. It evidently still answers, but reviving it here
      // would silently undo the retirement on the peer's very next message. Only a cancellation of the announcement,
      // or an administrator, brings it back.
      return;
    }

    boolean needsSave = false;

    // Server communicated with us, so it's online - except when the message it just sent is the announcement that it
    // is going offline. Forcing SOS_ONLINE there overwrote the very transition being announced, so a graceful shutdown
    // left every peer recording the instance as online with all entities closed until an outbound send failed.
    if (envelope.messageCode != GNetCoreMessageCode.GT_NET_OFFLINE_ALL_C.getValue()
        && localRemoteEntry.getServerOnline() != GNetServerOnlineStatusTypes.SOS_ONLINE) {
      localRemoteEntry.setServerOnline(GNetServerOnlineStatusTypes.SOS_ONLINE);
      needsSave = true;
    }

    // Update busy status from envelope and adjust entity serverState accordingly
    if (localRemoteEntry.isServerBusy() != envelope.serverBusy) {
      localRemoteEntry.setServerBusy(envelope.serverBusy);
      needsSave = true;

      if (envelope.serverBusy) {
        localRemoteEntry.getGnetEntities().forEach(entity -> entity.setServerState(GNetServerStateTypes.SS_CLOSED));
      } else {
        localRemoteEntry.getGnetEntities().stream().filter(entity -> entity.isAccepting())
            .forEach(entity -> entity.setServerState(GNetServerStateTypes.SS_OPEN));
      }
    }

    // Time zone, capabilities, the daily limit and the entity kinds the peer publishes about itself
    needsSave |= GNetPublishedStateSync.apply(localRemoteEntry, envelope.sourceGNet);

    if (needsSave) {
      gnetJpaRepository.save(localRemoteEntry);
    }
  }

  /**
   * Marks a peer offline when an outbound transport attempt could not reach the server at all.
   *
   * @param targetGNet the unreachable remote peer
   */
  public void markOfflineIfReachabilityLost(GNet targetGNet) {
    if (targetGNet.getServerOnline() != GNetServerOnlineStatusTypes.SOS_OFFLINE) {
      targetGNet.setServerOnline(GNetServerOnlineStatusTypes.SOS_OFFLINE);
      gnetJpaRepository.save(targetGNet);
    }
  }
}
