package grafiosch.repository;

import java.util.List;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMaintenanceWindow;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.model.GNetMessageAttemptView;
import grafiosch.gnet.model.GNetWithMessages;

/**
 * Custom repository interface for GTNet entity persistence, lifecycle operations, and UI overview queries not covered
 * by Spring Data JPA.
 *
 * <p>
 * Outgoing message submission, incoming M2M dispatch, and SQL configuration export/import live in dedicated services
 * under {@code grafiosch.gnet}.
 * </p>
 *
 * @see BaseRepositoryCustom for base repository interface
 */
public interface GNetJpaRepositoryCustom extends BaseRepositoryCustom<GNet> {

  /**
   * Updates a GTNet entity with selective attribute modifications. Only attributes marked with appropriate update
   * annotations will be changed. When serverBusy or entity settings change on the local entry, schedules a settings
   * broadcast to connected peers.
   *
   * @param gnet the entity containing new values to save
   * @return the updated GTNet entity
   * @throws Exception if the save operation fails or validation errors occur
   */
  GNet saveOnlyAttributes(GNet gnet) throws Exception;

  /**
   * Retrieves all GTNet domains with message counts for lazy loading.
   *
   * <p>
   * Combines multiple queries into a single response for efficient UI rendering:
   * <ul>
   * <li>All GTNet entries (domains)</li>
   * <li>Message counts per domain (for determining if expander should show)</li>
   * <li>The local instance's GTNet ID (for highlighting)</li>
   * </ul>
   * Messages are loaded lazily via {@link #getMessagesByIdGNet(Integer)} when expanded.
   * </p>
   *
   * @return combined DTO for the GTNet setup screen
   */
  GNetWithMessages getAllGNetsWithMessages();

  /**
   * Retrieves the announced maintenance windows of one GTNet domain, most recent first. Loaded lazily when the
   * maintenance panel of the expanded row is opened; the counts alone come with {@link #getAllGNetsWithMessages()}.
   *
   * @param idGNet the domain whose windows are wanted
   * @return the windows of that domain, empty when it announced none
   */
  List<GNetMaintenanceWindow> getMaintenanceWindowsByIdGNet(Integer idGNet);

  /** Returns the per-target outcomes of messages stored under one GTNet entry. */
  List<GNetMessageAttemptView> getMessageAttemptsByIdGNet(Integer idGNet);

  /**
   * Retrieves all messages for a specific GTNet domain. Used for lazy loading when a row is expanded in the UI.
   *
   * @param idGNet the GTNet domain ID
   * @return list of messages ordered by timestamp descending (newest first)
   */
  List<GNetMessage> getMessagesByIdGNet(Integer idGNet);

  /**
   * Deletes a batch of GTNet messages along with their cascade-deleted responses. Validates that all specified messages
   * are deletable before performing deletion.
   *
   * @param idGNetMessageList the IDs of the messages to delete
   */
  void deleteMessageBatch(List<Integer> idGNetMessageList);

  /**
   * Deletes a GTNet server entry and all its dependent data via cascade.
   *
   * Validates that the entry is not the local server's own entry and, while the handshake with this server is intact,
   * that there are no pending request-response messages with it. After a reset handshake no answer can be authenticated
   * any more, so open requests no longer block the deletion and are removed with the entry.
   *
   * @param idGNet the ID of the GTNet entry to delete
   */
  void deleteGNet(Integer idGNet);

  /**
   * Triggers an immediate online-status check for a single GTNet peer.
   *
   * <p>
   * Behaviour mirrors the scheduled {@code GNetServerStatusCheckTask} but for one peer:
   * <ul>
   * <li>If the outbound handshake is complete, the peer is pinged. Its {@code serverOnline}, {@code serverBusy} and
   * child {@code GNetEntity.serverState} values are updated and persisted.</li>
   * <li>If the outbound handshake is incomplete ({@code tokenRemote} is null), the peer is set to {@code SOS_UNKNOWN}
   * and all its entities are closed.</li>
   * <li>If the target is the local server entry or the local entry is not configured, the peer is returned
   * unchanged.</li>
   * </ul>
   *
   * @param idGNet the ID of the remote GTNet entry to probe
   * @return the updated {@link GNet} entity
   * @throws java.util.NoSuchElementException if no GTNet entry exists with the given ID
   */
  GNet checkPeerStatusNow(Integer idGNet);

  /**
   * Clears the credentials this instance shares with one peer, so that a fresh first handshake from that peer is
   * admitted again.
   *
   * <p>
   * Only the credentials are dropped. The peer row, its messages, its exchange kinds and the operator's settings for it
   * - connection timeout, server list grant, violation count - all survive, which is what separates this from deleting
   * the peer. Because the peer can no longer be reached, it is left {@code SOS_UNKNOWN} with its entities closed,
   * exactly as a peer that was never handshaked.
   * </p>
   *
   * @param idGNet the ID of the remote GTNet entry whose handshake is to be reset
   * @return every GTNet entry with its messages, so the caller can refresh its table
   * @throws grafiosch.exceptions.DataViolationException if the ID names the local server entry
   * @throws java.util.NoSuchElementException            if no GTNet entry exists with the given ID
   */
  GNetWithMessages resetHandshake(Integer idGNet);
}
