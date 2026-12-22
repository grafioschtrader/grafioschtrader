package grafiosch.repository;

import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetEntity;
import grafiosch.entities.GNetMaintenanceWindow;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.gnet.AcceptRequestTypes;
import grafiosch.gnet.ExchangeKindTypeRegistry;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetInstanceProbeService;
import grafiosch.gnet.GNetMessageCodeRegistry;
import grafiosch.gnet.GNetServerOnlineStatusTypes;
import grafiosch.gnet.GNetStatusCheckService;
import grafiosch.gnet.GNetTimeoutHelper;
import grafiosch.gnet.IExchangeKindType;
import grafiosch.gnet.MessageVisibility;
import grafiosch.gnet.SendReceivedType;
import grafiosch.gnet.dataset.GNetDatasetRegistry;
import grafiosch.gnet.model.ExchangeKindTypeInfo;
import grafiosch.gnet.model.GNetMessageAttemptView;
import grafiosch.gnet.model.GNetWithMessages;
import grafiosch.types.TaskDataExecPriority;
import grafiosch.types.TaskTypeBase;
import jakarta.transaction.Transactional;

/**
 * Custom repository implementation for {@link GNet} entity persistence, peer lifecycle operations, and UI overview
 * queries.
 */
public class GNetJpaRepositoryImpl extends BaseRepositoryImpl<GNet> implements GNetJpaRepositoryCustom {

  private static final Logger log = LoggerFactory.getLogger(GNetJpaRepositoryImpl.class);

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private GNetConfigJpaRepository gnetConfigJpaRepository;

  @Autowired
  private GNetMessageJpaRepository gnetMessageJpaRepository;

  @Autowired
  private GNetMessageAttemptJpaRepository gnetMessageAttemptJpaRepository;

  @Autowired
  private GNetMaintenanceWindowJpaRepository gnetMaintenanceWindowJpaRepository;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private ExchangeKindTypeRegistry exchangeKindTypeRegistry;

  @Autowired
  private GNetMessageCodeRegistry messageCodeRegistry;

  @Autowired
  private GNetStatusCheckService statusCheckService;

  @Autowired
  private GNetInstanceProbeService instanceProbeService;

  @Autowired
  private GNetDatasetRegistry datasetRegistry;

  @Override
  @Transactional
  public GNet saveOnlyAttributes(GNet gnet) throws Exception {
    GNet existingEntity = gnetJpaRepository.findById(gnet.getIdGNet()).orElse(null);
    return saveOnlyAttributes(gnet, existingEntity, getUpdatePropertyLevels(existingEntity));
  }

  @Override
  @Transactional
  public GNetWithMessages getAllGNetsWithMessages() {
    Map<Integer, List<Integer>> outgoingPendingReplies = groupPendingByGNet(gnetMessageJpaRepository
        .findUnansweredRequests(SendReceivedType.SEND.getValue(), messageCodeRegistry.requestCodesRequiringResponse()));
    Map<Integer, List<Integer>> incomingPendingReplies = groupPendingByGNet(
        gnetMessageJpaRepository.findUnansweredRequests(SendReceivedType.RECEIVED.getValue(),
            messageCodeRegistry.requestCodesRequiringResponse()));

    Map<Integer, Integer> gnetMessageCountMap = gnetMessageJpaRepository.countMessagesByIdGNet(visibilitiesForCaller());

    Integer idOpenDiscontinuedMessage = gnetMessageJpaRepository.findOpenDiscontinuedMessage(
        SendReceivedType.SEND.getValue(), GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_ALL_C.getValue(),
        GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C.getValue());

    Integer idOpenMaintenanceMessage = gnetMessageJpaRepository.findOpenMaintenanceMessage(
        SendReceivedType.SEND.getValue(), GNetCoreMessageCode.GT_NET_MAINTENANCE_ALL_C.getValue(),
        GNetCoreMessageCode.GT_NET_MAINTENANCE_CANCEL_ALL_C.getValue());

    Map<Integer, Integer> gnetMaintenanceWindowCountMap = gnetMaintenanceWindowJpaRepository.countPerGNet().stream()
        .collect(Collectors.toMap(row -> (Integer) row[0], row -> ((Number) row[1]).intValue()));

    Map<Integer, Integer> gnetMessageAttemptCountMap = isAdminCaller()
        ? gnetMessageAttemptJpaRepository.countBySourceIdGNet()
        : Map.of();

    List<ExchangeKindTypeInfo> exchangeKindTypes = exchangeKindTypeRegistry.getAllKinds().stream()
        .map(ExchangeKindTypeInfo::new).collect(Collectors.toList());

    return new GNetWithMessages(gnetJpaRepository.findAll(), gnetMessageCountMap, outgoingPendingReplies,
        incomingPendingReplies, globalparametersJpaRepository.getGNetMyEntryID(), idOpenDiscontinuedMessage,
        idOpenMaintenanceMessage, gnetMaintenanceWindowCountMap, gnetMessageAttemptCountMap, exchangeKindTypes);
  }

  @Override
  public List<GNetMaintenanceWindow> getMaintenanceWindowsByIdGNet(Integer idGNet) {
    return gnetMaintenanceWindowJpaRepository.findByIdGNetOrderByFromDateTimeDesc(idGNet);
  }

  @Override
  public List<GNetMessageAttemptView> getMessageAttemptsByIdGNet(Integer idGNet) {
    return gnetMessageAttemptJpaRepository.findViewsBySourceIdGNet(idGNet);
  }

  @Override
  public List<GNetMessage> getMessagesByIdGNet(Integer idGNet) {
    List<GNetMessage> messages = gnetMessageJpaRepository.findByIdGNetAndVisibilityInOrderByTimestampDesc(idGNet,
        visibilitiesForCaller());

    Set<Integer> outgoingPendingIds = groupPendingByGNet(gnetMessageJpaRepository
        .findUnansweredRequests(SendReceivedType.SEND.getValue(), messageCodeRegistry.requestCodesRequiringResponse()))
            .getOrDefault(idGNet, List.of()).stream().collect(Collectors.toSet());
    Set<Integer> incomingPendingIds = groupPendingByGNet(gnetMessageJpaRepository.findUnansweredRequests(
        SendReceivedType.RECEIVED.getValue(), messageCodeRegistry.requestCodesRequiringResponse()))
            .getOrDefault(idGNet, List.of()).stream().collect(Collectors.toSet());

    gnetMessageJpaRepository.computeCanDeleteFlags(messages, outgoingPendingIds, incomingPendingIds);

    return messages;
  }

  @Override
  public GNet saveOnlyAttributes(final GNet gnet, final GNet existingEntity,
      final Set<Class<? extends Annotation>> updatePropertyLevelClasses) throws Exception {

    Integer myInstanceEntry = globalparametersJpaRepository.getGNetMyEntryID();
    int connectionTimeout = GNetTimeoutHelper.resolveTimeout(gnet, globalparametersJpaRepository);
    if (gnetJpaRepository.count() == 0) {
      instanceProbeService.validateReachable(gnet.getDomainRemoteName(), connectionTimeout);
    }

    boolean isMyEntry = myInstanceEntry != null && myInstanceEntry.equals(gnet.getIdGNet());
    boolean settingsChanged = isMyEntry && existingEntity != null && hasSettingsChanged(existingEntity, gnet);
    // Only an instance without a valid own entry claims one, so a peer entry saved later never takes over the identity.
    // A pointer at a row that no longer exists (left behind by a database import) counts as no own entry.
    boolean claimsOwnEntry = !isMyEntry && (myInstanceEntry == null || !gnetJpaRepository.existsById(myInstanceEntry))
        && instanceProbeService.isThisInstance(gnet.getDomainRemoteName(), connectionTimeout);

    validateEntityPushSupport(gnet);
    keepEntitiesOfUnknownKinds(gnet, existingEntity);

    GNet gnetNew = RepositoryHelper.saveOnlyAttributes(gnetJpaRepository, gnet, existingEntity,
        updatePropertyLevelClasses);
    if (isMyEntry || claimsOwnEntry) {
      if (claimsOwnEntry) {
        globalparametersJpaRepository.saveGNetMyEntryID(gnetNew.getIdGNet());
      }
      boolean changed = datasetRegistry.publish(gnetNew);
      if (gnetNew.getServerOnline() != GNetServerOnlineStatusTypes.SOS_ONLINE) {
        gnetNew.setServerOnline(GNetServerOnlineStatusTypes.SOS_ONLINE);
        changed = true;
      }
      if (changed) {
        gnetNew = gnetJpaRepository.save(gnetNew);
      }
    }

    if (settingsChanged) {
      taskDataChangeJpaRepository
          .save(new TaskDataChange(TaskTypeBase.GTNET_SETTINGS_BROADCAST, TaskDataExecPriority.PRIO_NORMAL));
      log.info("Scheduled GTNet settings broadcast task for immediate execution");
    }

    return gnetNew;
  }

  @Override
  @Transactional
  public void deleteMessageBatch(List<Integer> idGNetMessageList) {
    Set<Integer> outgoingPendingIds = gnetMessageJpaRepository
        .findUnansweredRequests(SendReceivedType.SEND.getValue(), messageCodeRegistry.requestCodesRequiringResponse())
        .stream().map(row -> ((Number) row[1]).intValue()).collect(Collectors.toSet());
    Set<Integer> incomingPendingIds = gnetMessageJpaRepository
        .findUnansweredRequests(SendReceivedType.RECEIVED.getValue(),
            messageCodeRegistry.requestCodesRequiringResponse())
        .stream().map(row -> ((Number) row[1]).intValue()).collect(Collectors.toSet());

    gnetMessageJpaRepository.deleteBatch(idGNetMessageList, outgoingPendingIds, incomingPendingIds);
  }

  @Override
  @Transactional
  public void deleteGNet(Integer idGNet) {
    Integer myEntryId = globalparametersJpaRepository.getGNetMyEntryID();
    if (idGNet.equals(myEntryId)) {
      throw new DataViolationException("g.net", "g.gtnet.cannot.delete.own.entry", null);
    }
    GNet peer = gnetJpaRepository.findById(idGNet).orElseThrow();
    // Open requests only protect a peer that can still answer them. Without both tokens no answer can be
    // authenticated in either direction, so after a reset handshake the open requests are dead and go with the peer.
    boolean relationshipAlive = peer.getGnetConfig() != null && peer.getGnetConfig().isAuthorizedRemoteEntry();
    boolean hasPending = relationshipAlive && (gnetMessageJpaRepository
        .findUnansweredRequests(SendReceivedType.SEND.getValue(), messageCodeRegistry.requestCodesRequiringResponse())
        .stream().anyMatch(row -> ((Number) row[0]).intValue() == idGNet)
        || gnetMessageJpaRepository
            .findUnansweredRequests(SendReceivedType.RECEIVED.getValue(),
                messageCodeRegistry.requestCodesRequiringResponse())
            .stream().anyMatch(row -> ((Number) row[0]).intValue() == idGNet));
    if (hasPending) {
      throw new DataViolationException("g.net", "g.gtnet.pending.messages.exist", null);
    }
    gnetJpaRepository.deleteById(idGNet);
  }

  @Override
  @Transactional
  public GNetWithMessages resetHandshake(Integer idGNet) {
    Integer myEntryId = globalparametersJpaRepository.getGNetMyEntryID();
    if (idGNet.equals(myEntryId)) {
      throw new DataViolationException("g.net", "g.gtnet.cannot.reset.own.entry", null);
    }
    GNet peer = gnetJpaRepository.findById(idGNet).orElseThrow();
    GNetConfig gnetConfig = peer.getGnetConfig();
    if (gnetConfig != null) {
      gnetConfig.setTokenThis(null);
      gnetConfig.setTokenRemote(null);
      gnetConfig.setTokenThisPrevious(null);
      gnetConfig.setTokenThisPreviousValidUntil(null);
      gnetConfig.setHandshakeTimestamp(null);
      gnetConfig.setReconnectRequestedTime(null);
      gnetConfigJpaRepository.save(gnetConfig);
      log.info("Handshake reset for peer {}; it may handshake again", peer.getDomainRemoteName());
    }
    // Without a token the peer can no longer be probed, so it is put into the state of a peer that was never
    // handshaked rather than left at the status its last successful contact wrote.
    statusCheckService.markUnverifiable(peer);
    return this.getAllGNetsWithMessages();
  }

  @Override
  public GNet checkPeerStatusNow(Integer idGNet) {
    GNet peer = gnetJpaRepository.findById(idGNet).orElseThrow();

    Integer myEntryId = globalparametersJpaRepository.getGNetMyEntryID();
    if (myEntryId == null || idGNet.equals(myEntryId)) {
      return peer;
    }
    GNet myGNet = gnetJpaRepository.findById(myEntryId).orElse(null);
    if (myGNet == null) {
      return peer;
    }

    if (peer.getGnetConfig() == null || peer.getGnetConfig().getTokenRemote() == null) {
      return statusCheckService.markUnverifiable(peer);
    }
    return statusCheckService.checkAndUpdatePeer(peer, myGNet);
  }

  private Map<Integer, List<Integer>> groupPendingByGNet(List<Object[]> queryResult) {
    return queryResult.stream().collect(Collectors.groupingBy(row -> ((Number) row[0]).intValue(),
        Collectors.mapping(row -> ((Number) row[1]).intValue(), Collectors.toList())));
  }

  private boolean hasSettingsChanged(GNet existing, GNet updated) {
    if (!Objects.equals(existing.getDailyRequestLimit(), updated.getDailyRequestLimit())) {
      return true;
    }
    if (existing.isServerBusy() != updated.isServerBusy()) {
      return true;
    }
    for (GNetEntity updatedEntity : updated.getGnetEntities()) {
      GNetEntity existingEntity = existing.getEntityByKind(updatedEntity.getEntityKindValue()).orElse(null);
      if (existingEntity == null) {
        return true;
      }
      if (existingEntity.getAcceptRequest() != updatedEntity.getAcceptRequest()
          || existingEntity.getServerState() != updatedEntity.getServerState()
          || !Objects.equals(existingEntity.getMaxLimit(), updatedEntity.getMaxLimit())) {
        return true;
      }
    }
    return false;
  }

  /**
   * Adds the stored rows of exchange kinds this version does not know. The editor builds its list from the known kinds,
   * and a row missing in the received list is deleted, with the grant and the settings that belong to it.
   */
  private void keepEntitiesOfUnknownKinds(GNet gnet, GNet existingEntity) {
    if (existingEntity == null || existingEntity == gnet) {
      return;
    }
    existingEntity.getGnetEntities().stream()
        .filter(stored -> !exchangeKindTypeRegistry.hasKind(stored.getEntityKindValue()))
        .filter(stored -> gnet.getEntityByKind(stored.getEntityKindValue()).isEmpty())
        .forEach(gnet.getGnetEntities()::add);
  }

  private void validateEntityPushSupport(GNet gnet) {
    for (GNetEntity entity : gnet.getGnetEntities()) {
      if (entity.getAcceptRequest() == AcceptRequestTypes.AC_PUSH_OPEN) {
        IExchangeKindType kind = exchangeKindTypeRegistry.getByValue(entity.getEntityKindValue());
        if (kind != null && !kind.supportsPush()) {
          throw new DataViolationException("accept.request", "g.gtnet.entity.push.not.supported",
              new Object[] { kind.name() });
        }
      }
    }
  }

  private User getAuthenticatedUserOrNull() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return authentication != null && authentication.getDetails() instanceof User user ? user : null;
  }

  private List<Byte> visibilitiesForCaller() {
    return MessageVisibility.visibleTo(isAdminCaller());
  }

  private boolean isAdminCaller() {
    User user = getAuthenticatedUserOrNull();
    return user != null && UserAccessHelper.isAdmin(user);
  }
}
