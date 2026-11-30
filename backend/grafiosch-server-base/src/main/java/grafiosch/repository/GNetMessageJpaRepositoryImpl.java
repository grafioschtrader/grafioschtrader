package grafiosch.repository;

import java.lang.annotation.Annotation;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;

import grafiosch.entities.GNetMessage;
import grafiosch.exceptions.DataViolationException;
import grafiosch.gnet.DeliveryStatus;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCodeRegistry;
import grafiosch.gnet.GNetProtocolDescriptor;
import grafiosch.gnet.GNetTime;
import grafiosch.gnet.MessageParamDateParser;
import grafiosch.gnet.MessageVisibility;

public class GNetMessageJpaRepositoryImpl extends BaseRepositoryImpl<GNetMessage>
    implements GNetMessageJpaRepositoryCustom {

  /** How far a reply chain is followed upwards before the walk gives up; a real conversation is far shorter. */
  private static final int MAX_THREAD_DEPTH = 100;

  @Autowired
  private GNetMessageJpaRepository gnetMessageJpaRepository;

  @Autowired
  private GNetMessageCodeRegistry messageCodeRegistry;

  @Override
  public GNetMessage saveMsg(GNetMessage gnetMessage) {
    gnetMessage.checkAndUpdateSomeValues();
    enforceVisibilityInheritance(gnetMessage);
    return gnetMessageJpaRepository.save(gnetMessage);
  }

  /**
   * Forces a reply into the visibility of the conversation it joins.
   *
   * <p>
   * The rule is one-directional: an {@code ADMIN_ONLY} thread stays {@code ADMIN_ONLY} for every message in it, while a
   * thread that is visible to all users leaves each reply its own choice. It is decided by the <b>root</b> of the
   * thread rather than by the immediate parent, so a row saved outside this chain — a reply that arrives over the wire,
   * an older row written before the rule existed — cannot open a private conversation from the middle.
   * </p>
   *
   * @param gnetMessage the message being saved
   */
  private void enforceVisibilityInheritance(GNetMessage gnetMessage) {
    if (gnetMessage.getReplyTo() == null) {
      return;
    }
    GNetMessage root = resolveThreadRoot(gnetMessage.getReplyTo());
    if (root != null && root.getVisibility() == MessageVisibility.ADMIN_ONLY) {
      gnetMessage.setVisibility(MessageVisibility.ADMIN_ONLY);
    }
  }

  /**
   * Walks up a conversation to the message that started it.
   *
   * <p>
   * The depth is capped: {@code reply_to} is an ordinary column with no constraint that forbids a cycle, and a
   * corrupted one must not turn a save into an endless loop. A chain longer than the cap yields the deepest ancestor
   * reached, which is still an ancestor and therefore still safe to inherit from.
   * </p>
   *
   * @param idGNetMessage the message a reply points at
   * @return the root of that thread, or null when the chain is broken
   */
  private GNetMessage resolveThreadRoot(Integer idGNetMessage) {
    GNetMessage current = gnetMessageJpaRepository.findByIdGNetMessage(idGNetMessage);
    for (int depth = 0; depth < MAX_THREAD_DEPTH; depth++) {
      if (current == null || current.getReplyTo() == null) {
        return current;
      }
      GNetMessage parent = gnetMessageJpaRepository.findByIdGNetMessage(current.getReplyTo());
      if (parent == null || parent.getIdGNetMessage().equals(current.getIdGNetMessage())) {
        return current;
      }
      current = parent;
    }
    return current;
  }

  @Override
  public GNetMessage saveOnlyAttributes(GNetMessage entity, GNetMessage existingEntity,
      Set<Class<? extends Annotation>> updatePropertyLevelClasses) throws Exception {
    return gnetMessageJpaRepository.saveMsg(entity);
  }

  @Override
  public void computeCanDeleteFlags(List<GNetMessage> messages, Set<Integer> outgoingPendingIds,
      Set<Integer> incomingPendingIds) {
    LocalDateTime now = GNetTime.now();
    for (GNetMessage msg : messages) {
      msg.setCanDelete(canDeleteMessage(msg, outgoingPendingIds, incomingPendingIds, now));
    }
  }

  /**
   * Determines if a message can be deleted based on the deletion rules.
   *
   * @param msg                the message to check
   * @param outgoingPendingIds set of outgoing message IDs awaiting responses
   * @param incomingPendingIds set of incoming message IDs awaiting responses
   * @param now                current date/time for comparison
   * @return true if the message can be deleted
   */
  private boolean canDeleteMessage(GNetMessage msg, Set<Integer> outgoingPendingIds, Set<Integer> incomingPendingIds,
      LocalDateTime now) {
    // Response messages (replyTo set) are cascade-deleted - don't show checkbox
    if (msg.getReplyTo() != null) {
      return false;
    }

    // Through the protocol registry, not the core enum: that lookup resolves nothing above 54, so every application
    // code fell through to "deletable" and no pending payload request was ever protected.
    GNetProtocolDescriptor descriptor = messageCodeRegistry.getDescriptor(msg.getMessageCodeValue());
    GNetCoreMessageCode coreCode = GNetCoreMessageCode.getByValue(msg.getMessageCodeValue());

    // Messages with FAILED delivery status are always deletable
    if (msg.getDeliveryStatus() == DeliveryStatus.FAILED) {
      return true;
    }

    // GT_NET_OFFLINE_ALL_C (20): always deletable
    if (coreCode == GNetCoreMessageCode.GT_NET_OFFLINE_ALL_C) {
      return true;
    }

    // A request whose answer is still outstanding: NOT deletable
    if (descriptor != null && descriptor.blocksDeletion()) {
      if (outgoingPendingIds.contains(msg.getIdGNetMessage()) || incomingPendingIds.contains(msg.getIdGNetMessage())) {
        return false;
      }
    }

    // GT_NET_MAINTENANCE_ALL_C (24): deletable if fromDateTime is in the past
    if (coreCode == GNetCoreMessageCode.GT_NET_MAINTENANCE_ALL_C) {
      LocalDateTime fromDateTime = getDateTimeParam(msg, "fromDateTime");
      return fromDateTime != null && fromDateTime.isBefore(now);
    }

    // GT_NET_OPERATION_DISCONTINUED_ALL_C (25): deletable if closeStartDate is in the past
    if (coreCode == GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_ALL_C) {
      LocalDateTime closeStartDate = getDateTimeParam(msg, "closeStartDate");
      return closeStartDate != null && closeStartDate.isBefore(now);
    }

    // Default: deletable
    return true;
  }

  /**
   * Extracts a LocalDateTime parameter from the message's parameter map. {@code closeStartDate} is a plain date and the
   * two producers of these parameters do not agree on a format, so the shared lenient parser is used rather than a
   * local one.
   */
  private LocalDateTime getDateTimeParam(GNetMessage msg, String paramName) {
    return MessageParamDateParser.parseDateTime(msg.getGnetMessageParamMap(), paramName);
  }

  @Override
  public void deleteBatch(List<Integer> idGNetMessageList, Set<Integer> outgoingPendingIds,
      Set<Integer> incomingPendingIds) {
    LocalDateTime now = GNetTime.now();
    List<GNetMessage> messagesToDelete = new ArrayList<>();

    // Validate all messages are deletable before deleting any
    for (Integer id : idGNetMessageList) {
      GNetMessage msg = gnetMessageJpaRepository.findById(id).orElse(null);
      if (msg == null) {
        continue;
      }
      if (!canDeleteMessage(msg, outgoingPendingIds, incomingPendingIds, now)) {
        throw new DataViolationException("id.gtnet.message", "g.gtnet.message.cannot.delete", new Object[] { id });
      }
      messagesToDelete.add(msg);
    }

    // Delete messages and their cascade responses
    for (GNetMessage msg : messagesToDelete) {
      // First delete any responses (messages with replyTo pointing to this message)
      List<GNetMessage> responses = gnetMessageJpaRepository.findByReplyTo(msg.getIdGNetMessage());
      for (GNetMessage response : responses) {
        gnetMessageJpaRepository.delete(response);
      }
      // Then delete the message itself
      gnetMessageJpaRepository.delete(msg);
    }
  }

}
