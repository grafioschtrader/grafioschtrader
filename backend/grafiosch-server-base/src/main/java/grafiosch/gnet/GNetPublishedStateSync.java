package grafiosch.gnet;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetEntity;
import grafiosch.gnet.dataset.GNetDatasetAnnouncement;
import grafiosch.gnet.m2m.model.GNetEntityPublicDTO;
import grafiosch.gnet.m2m.model.GNetPublicDTO;

/**
 * Copies what a peer publishes about itself in {@code MessageEnvelope.sourceGNet} onto the local entry that represents
 * that peer. Every envelope a peer sends carries this description, the answer to a ping included, so both the message
 * dispatch and the status check apply it through this one place instead of each keeping its own subset.
 *
 * <p>
 * Only published attributes are taken over: time zone, spread capability, the daily request limit the peer grants us,
 * and per entity kind its acceptRequest, serverState, maxLimit and datasets. The local configuration of an entity kind,
 * the {@code GNetConfigEntity} that carries the grant, is never touched, so a peer cannot grant itself anything by what
 * it publishes.
 * </p>
 */
public final class GNetPublishedStateSync {

  private static final Logger log = LoggerFactory.getLogger(GNetPublishedStateSync.class);

  private GNetPublishedStateSync() {
  }

  /**
   * Applies the published description of a peer to the local entry representing it. Nothing is saved here; the caller
   * persists the entry when this method reports a change.
   *
   * @param localRemoteEntry the local entry of the peer, changed in place
   * @param published        what the peer published about itself, may be null when an envelope carries none
   * @return true when at least one attribute or entity of the local entry changed
   */
  public static boolean apply(GNet localRemoteEntry, GNetPublicDTO published) {
    if (published == null) {
      return false;
    }
    boolean changed = false;
    if (published.getTimeZone() != null && !published.getTimeZone().equals(localRemoteEntry.getTimeZone())) {
      localRemoteEntry.setTimeZone(published.getTimeZone());
      changed = true;
    }
    if (published.isSpreadCapability() != localRemoteEntry.isSpreadCapability()) {
      localRemoteEntry.setSpreadCapability(published.isSpreadCapability());
      changed = true;
    }
    // The limit the peer accepts from us, which our outgoing guard measures against
    if (!Objects.equals(published.getDailyRequestLimit(), localRemoteEntry.getDailyRequestLimit())) {
      localRemoteEntry.setDailyRequestLimit(published.getDailyRequestLimit());
      changed = true;
    }
    changed |= applyEntities(localRemoteEntry, published.getGnetEntities());
    return changed;
  }

  /**
   * Takes over the exchange kinds a peer published. This is the only place that does so, for a handshake as well as for
   * every later envelope.
   *
   * <p>
   * A non-empty list is the complete publication: a stored kind missing in it is no longer offered, so it is closed and
   * its datasets are cleared, while its row and with it the grant stay. A missing or empty list says nothing, because
   * an own entry always has entities. Nothing a peer publishes can make the save of its entry fail; an invalid
   * {@code maxLimit} or announcement only costs the peer its datasets, prices and metadata continue.
   * </p>
   *
   * @param localEntry the local entry of the peer, changed in place
   * @param published  the entity kinds the peer published, may be null
   * @return true if any changes were made
   */
  public static boolean applyEntities(GNet localEntry, List<GNetEntityPublicDTO> published) {
    if (published == null || published.isEmpty()) {
      return false;
    }
    boolean changed = false;
    Set<Byte> publishedKinds = new HashSet<>();
    for (GNetEntityPublicDTO source : published) {
      if (publishedKinds.add(source.getEntityKind())) {
        changed |= applyEntity(localEntry, source);
      }
    }
    for (GNetEntity stored : localEntry.getGnetEntities()) {
      if (!publishedKinds.contains(stored.getEntityKindValue())) {
        changed |= update(stored::getAcceptRequest, stored::setAcceptRequest, AcceptRequestTypes.AC_CLOSED);
        changed |= update(stored::getDatasets, stored::setDatasets, null);
      }
    }
    return changed;
  }

  private static boolean applyEntity(GNet localEntry, GNetEntityPublicDTO source) {
    GNetEntity target = localEntry.getOrCreateEntityByKind(source.getEntityKind());
    boolean validLimit = source.getMaxLimit() == null
        || source.getMaxLimit() >= GNetEntity.MIN_LIMIT && source.getMaxLimit() <= GNetEntity.MAX_LIMIT;
    // The local config is not synchronized: the exchange direction is a local decision
    boolean changed = target.getIdGNetEntity() == null;
    changed |= update(target::getAcceptRequest, target::setAcceptRequest,
        Objects.requireNonNullElse(source.getAcceptRequest(), AcceptRequestTypes.AC_CLOSED));
    changed |= update(target::getServerState, target::setServerState,
        Objects.requireNonNullElse(source.getServerState(), GNetServerStateTypes.SS_NONE));
    if (validLimit) {
      changed |= update(target::getMaxLimit, target::setMaxLimit,
          Objects.requireNonNullElse(source.getMaxLimit(), GNetEntity.DEFAULT_MAX_LIMIT));
    } else {
      log.warn("Peer {} published the invalid limit {} for kind {}; its datasets are ignored", localEntry.getIdGNet(),
          source.getMaxLimit(), source.getEntityKind());
    }
    changed |= update(target::getDatasets, target::setDatasets, validLimit ? readDatasets(localEntry, source) : null);
    return changed;
  }

  /**
   * Checks the announced datasets of one kind. One invalid entry discards the whole announcement, because the remaining
   * entries of a peer that writes a wrong list cannot be relied on either.
   *
   * @param localEntry the local entry of the peer, for the log
   * @param source     the published kind
   * @return the text to store, null when nothing usable was announced
   */
  private static String readDatasets(GNet localEntry, GNetEntityPublicDTO source) {
    if (source.getDatasets() == null) {
      return null;
    }
    List<Optional<GNetDatasetAnnouncement>> entries = source.getDatasets().stream().map(GNetDatasetAnnouncement::parse)
        .toList();
    String stored = entries.stream().allMatch(Optional::isPresent)
        ? GNetDatasetAnnouncement.join(entries.stream().flatMap(Optional::stream).toList())
        : null;
    if (stored != null && stored.length() <= GNetDatasetAnnouncement.MAX_LENGTH) {
      return stored;
    }
    if (!entries.isEmpty()) {
      log.warn("Peer {} published an invalid or too long list of datasets for kind {}; it is ignored",
          localEntry.getIdGNet(), source.getEntityKind());
    }
    return null;
  }

  private static <T> boolean update(Supplier<T> current, Consumer<T> setter, T value) {
    if (Objects.equals(current.get(), value)) {
      return false;
    }
    setter.accept(value);
    return true;
  }
}
