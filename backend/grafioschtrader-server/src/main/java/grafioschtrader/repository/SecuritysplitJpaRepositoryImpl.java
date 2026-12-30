package grafioschtrader.repository;

import java.text.ParseException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.lang3.SerializationUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.Globalparameters;
import grafiosch.entities.ProposeChangeEntity;
import grafiosch.entities.ProposeChangeField;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.repository.ProposeChangeEntityJpaRepository;
import grafiosch.repository.ProposeChangeFieldJpaRepository;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.service.DailyLimitService;
import grafiosch.types.OperationType;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.GlobalConstants;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.connector.ConnectorHelper;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.IsinRedirectException;
import grafioschtrader.dto.IMinMaxDateHistoryquote;
import grafioschtrader.dto.SecuritysplitDeleteAndCreateMultiple;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.gtnet.model.SplitGtnetDTO;
import grafioschtrader.repository.SecurityJpaRepository.SplitAdjustedHistoryquotes;
import grafioschtrader.repository.SecurityJpaRepository.SplitAdjustedHistoryquotesResult;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.service.SecurityActionTerms;
import grafioschtrader.task.exec.UpdateSplitForSecurityTask;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.TaskTypeExtended;

public class SecuritysplitJpaRepositoryImpl implements SecuritysplitJpaRepositoryCustom {

  /** Message key of the conflict when the stored splits differ from those the editor has read. */
  private static final String SPLITS_CHANGED_KEY = "gt.securitysplit.changed.meanwhile";

  private final Logger log = LoggerFactory.getLogger(this.getClass());

  @Autowired
  @Lazy
  private SecurityActionHintService securityActionHintService;

  @Autowired
  private SecuritysplitJpaRepository securitysplitJpaRepository;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private SecurityActionJpaRepository securityActionJpaRepository;

  @Autowired
  private SecurityActionApplicationJpaRepository securityActionApplicationJpaRepository;

  @Autowired
  private PlatformTransactionManager transactionManager;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private ProposeChangeEntityJpaRepository proposeChangeEntityJpaRepository;

  @Autowired
  private ProposeChangeFieldJpaRepository proposeChangeFieldJpaRepository;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired(required = false)
  private List<IFeedConnector> feedConnectors = new ArrayList<>();

  @Autowired
  private GlobalparametersService globalparametersService;

  @Autowired
  private DailyLimitService dailyLimitService;

  @Override
  public Map<Integer, List<Securitysplit>> getSecuritysplitMapByIdTenant(final Integer idTenant) {
    return getMapForList(securitysplitJpaRepository.getByIdTenant(idTenant));
  }

  @Override
  public Map<Integer, List<Securitysplit>> getSecuritysplitMapByIdSecuritycashaccount(
      final Integer idSecuritycashaccount) {
    return getMapForList(securitysplitJpaRepository.getByIdSecuritycashaccount(idSecuritycashaccount));
  }

  @Override
  public Map<Integer, List<Securitysplit>> getSecuritysplitMapByIdWatchlist(final Integer idWatchlist) {
    return getMapForList(securitysplitJpaRepository.getByIdWatchlist(idWatchlist));
  }

  @Override
  public Map<Integer, List<Securitysplit>> getSecuritysplitMapByIdSecuritycurrency(final Integer idSecuritycurrency) {
    return getMapForList(securitysplitJpaRepository.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecuritycurrency));
  }

  @Override
  @Transactional
  @Modifying
  public List<Securitysplit> deleteAndCreateMultiple(SecuritysplitDeleteAndCreateMultiple sdacm) {
    // The first statement of the transaction, so that the splits read afterwards are as recent as the lock
    Optional<Security> securityOpt = securityJpaRepository.findByIdForSecurityAction(sdacm.idSecuritycurrency);
    int maxSplits = globalparametersService.getMaxInstrumentSplits();
    if (sdacm.getSecuritysplits().length > maxSplits) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.max.instrument.splits.exceeded",
          new Object[] { maxSplits });
    }
    List<Securitysplit> securitysplitsExisting = securitysplitJpaRepository
        .findByIdSecuritycurrencyOrderBySplitDateAsc(sdacm.idSecuritycurrency);
    List<Securitysplit> wanted = Arrays.asList(sdacm.getSecuritysplits());
    if (securityOpt.isPresent() && !sameSplits(wanted, securitysplitsExisting)) {
      // Security split has changed
      if (!sameSplits(Arrays.asList(sdacm.getSecuritysplitsRead()), securitysplitsExisting)) {
        throw new ResponseStatusException(HttpStatus.CONFLICT, SPLITS_CHANGED_KEY);
      }
      requireUnchangedEventSplit(sdacm.idSecuritycurrency, wanted, securitysplitsExisting);
      return changeSecuritySplit(securityOpt.get(), sdacm, securitysplitsExisting);
    }
    return securitysplitsExisting;
  }

  private static boolean sameSplits(List<Securitysplit> splits1, List<Securitysplit> splits2) {
    return DataBusinessHelper.compareCollectionsUnSorted(splits1, splits2,
        (ss1, ss2) -> ss1.getSplitDate().equals(ss2.getSplitDate()) && ss1.getFromFactor().equals(ss2.getFromFactor())
            && ss1.getToFactor().equals(ss2.getToFactor()));
  }

  /**
   * Refuses a change of the split that expresses a recorded ISIN change of this security while a tenant has applied it.
   * The pair of the ISIN change was booked with the units this split gave; adding, changing or removing it would leave
   * a remainder of the old position.
   */
  private void requireUnchangedEventSplit(Integer idSecuritycurrency, List<Securitysplit> wanted,
      List<Securitysplit> existing) {
    for (SecurityAction isinChange : securityActionJpaRepository.findIsinChangesOf(idSecuritycurrency)) {
      if (!sameSplits(eventSplits(isinChange, wanted), eventSplits(isinChange, existing)) && isApplied(isinChange)) {
        throw new DataViolationException("split.date", "gt.security.action.event.split.applied",
            new Object[] { isinChange.getActionDate() });
      }
    }
  }

  /** Whether any tenant, a simulation environment included, has booked the pair of this ISIN change. */
  private boolean isApplied(SecurityAction isinChange) {
    return !securityActionApplicationJpaRepository
        .findBySecurityAction_IdSecurityActionAndReversedFalse(isinChange.getIdSecurityAction()).isEmpty();
  }

  private static List<Securitysplit> eventSplits(SecurityAction isinChange, List<Securitysplit> splits) {
    return splits.stream().filter(split -> SecurityActionTerms.isEventSplit(isinChange, split)).toList();
  }

  private List<Securitysplit> changeSecuritySplit(Security security, SecuritysplitDeleteAndCreateMultiple sdacm,
      List<Securitysplit> securitysplitsExisting) {

    boolean reloadHistoricalData = false;
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, security)) {
      // User can edit direct or edit a proposed edit

      for (final Securitysplit securitysplit : sdacm.getSecuritysplits()) {
        securitysplit.setIdSecuritycurrency(sdacm.idSecuritycurrency);
        securitysplit.setIdSecuritysplit(null);
        if (!security.isDerivedInstrument() && security.getFullLoadTimestamp() != null
            && !securitysplit.getSplitDate().isBefore(security.getFullLoadTimestamp().toLocalDate())) {
          // Date of last full load of history quote is older then youngest split date - >
          // Quotes must be reloaded
          reloadHistoricalData = true;
        }
      }
      securitysplitJpaRepository.deleteByIdSecuritycurrency(sdacm.idSecuritycurrency);
      if (security.canHaveSplitConnector()) {
        securitysplitsExisting = securitysplitJpaRepository
            .saveAll(new ArrayList<>(Arrays.asList(sdacm.getSecuritysplits())));

        if (reloadHistoricalData) {
          securityJpaRepository.reloadAsyncFullHistoryquote(security);
        }
      } else {
        securitysplitsExisting = new ArrayList<>();
      }
      securityActionHintService.refresh(List.of(sdacm.idSecuritycurrency));
      DividendSplitsHelper.queueDividendReload(security, securitysplitsExisting, taskDataChangeJpaRepository);
      // Adjust holdings
      taskDataChangeJpaRepository
          .save(new TaskDataChange(TaskTypeExtended.HOLDINGS_SECURITY_REBUILD, TaskDataExecPriority.PRIO_NORMAL,
              LocalDateTime.now(), security.getIdSecuritycurrency(), Security.class.getSimpleName()));
    } else {
      // User can't change splits directly if another user created the security ->
      // create a proposal change. This branch does not pass through UpdateCreate, so it books the daily budget of the
      // instrument itself: one unit of Security, the same unit UpdateCreate.checkProposeChangeAndSave charges for a
      // proposal on a Security. Without it the propose tables grow unbounded - propose_change_entity has no unique key
      // and the branch never mutates the splits, so compareCollectionsUnSorted never short-circuits a replay.
      dailyLimitService.check(user, Security.class.getSimpleName(), 1);
      final ProposeChangeEntity proposeChangeEntityNew = proposeChangeEntityJpaRepository.save(new ProposeChangeEntity(
          security.getClass().getSimpleName(), security.getId(), security.getCreatedBy(), sdacm.getNoteRequest()));
      proposeChangeFieldJpaRepository.save(new ProposeChangeField(Security.SPLIT_ARRAY,
          SerializationUtils.serialize(sdacm.getSecuritysplits()), proposeChangeEntityNew.getIdProposeRequest()));
      dailyLimitService.log(user.getIdUser(), Security.class.getSimpleName(), OperationType.ADD, 1);
    }
    return securitysplitsExisting;

  }

  private Map<Integer, List<Securitysplit>> getMapForList(final List<Securitysplit> securitysplits) {
    return securitysplits.stream()
        .collect(Collectors.groupingBy(Securitysplit::getIdSecuritycurrency, Collectors.toList()));
  }

  @Override
  public List<String> loadAllSplitDataFromConnectorForSecurity(Security security, LocalDate requestedSplitdate) {
    return loadSplitData(security, requestedSplitdate, true);
  }

  @Override
  public List<String> loadSplitDataOfSpinOffParent(Security security) {
    return loadSplitData(security, null, false);
  }

  @Override
  @Transactional
  public boolean takeOverSplitsOfPeer(Security security, List<SplitGtnetDTO> splits) {
    Integer idSecuritycurrency = security.getIdSecuritycurrency();
    List<Securitysplit> usable = splits.stream().filter(split -> split != null && split.usable())
        .map(split -> split.toSecuritysplit(idSecuritycurrency)).filter(this::fitsStoredPrices).toList();
    if (!security.canHaveSplitConnector() || usable.size() > globalparametersService.getMaxInstrumentSplits()
        || usable.stream().map(Securitysplit::getSplitDate).distinct().count() < usable.size()) {
      return false;
    }
    if (!usable.isEmpty()) {
      replaceConnectorSplits(idSecuritycurrency, usable);
    }
    return usable.size() == splits.size();
  }

  private boolean fitsStoredPrices(Securitysplit split) {
    LocalDate splitDate = split.getSplitDate();
    boolean unadjusted = split.isUnadjustedIn(
        historyquoteJpaRepository.findByIdSecuritycurrencyAndDateBetweenOrderByDate(split.getIdSecuritycurrency(),
            splitDate.minusDays(GlobalConstants.SPLIT_DAYS_LOOK_AHEAD_FOR_JUMP),
            splitDate.plusDays(GlobalConstants.SPLIT_DAYS_LOOK_AHEAD_FOR_JUMP)));
    if (unadjusted) {
      log.warn("Split {}:{} on {} of a GTNet peer is left out, the prices of security {} are not adjusted for it",
          split.getFromFactor(), split.getToFactor(), splitDate, split.getIdSecuritycurrency());
    }
    return !unadjusted;
  }

  private List<String> loadSplitData(Security security, LocalDate requestedSplitdate, boolean checkHistory) {
    List<String> errorMessages = new ArrayList<>();
    if (globalparametersService.getMaxSplitRetry() > security.getRetrySplitLoad()) {
      short retrySplitLoad = security.getRetrySplitLoad();
      LocalDateTime startedAt = SecurityActionHintService.now();
      try {
        IFeedConnector connector = ConnectorHelper.getConnectorByConnectorId(feedConnectors,
            security.getIdConnectorSplit(), IFeedConnector.FeedSupport.FS_SPLIT);
        if (connector == null) {
          throw new IllegalStateException("Split connector " + security.getIdConnectorSplit()
              + " is unavailable. Check the connector API key configuration.");
        }
        List<Securitysplit> securitysplitsRead = connector.getSplitHistory(security,
            LocalDate.parse(GlobalConstants.OLDEST_TRADING_DAY), getSplitToDate());
        updateSplitData(security, securitysplitsRead, requestedSplitdate, checkHistory);
        retrySplitLoad = 0;
      } catch (ParseException pe) {
        log.error(pe.getMessage() + "Offset: " + pe.getErrorOffset(), pe);
        errorMessages.add(pe.getMessage());
      } catch (final Exception ex) {
        retrySplitLoad++;
        log.error(ex.getMessage() + " " + security, ex);
        if (ex instanceof IsinRedirectException redirect) {
          securityActionHintService.reportRedirect(security, redirect, SecurityActionHint.SOURCE_SPLIT, startedAt);
        }
        errorMessages.add(ex.getMessage());
      }
      security.setRetrySplitLoad(retrySplitLoad);
      securityJpaRepository.save(security);
    }
    return errorMessages;
  }

  private LocalDate getSplitToDate() {
    Optional<Globalparameters> gpLastAppend = globalparametersService
        .getGlobalparametersByProperty(GlobalParamKeyDefault.GLOB_KEY_YOUNGEST_SPLIT_APPEND_DATE);
    return gpLastAppend.isPresent() ? gpLastAppend.get().getPropertyDate() : LocalDate.now().minusDays(1);
  }

  /**
   * Replaces the automatically created splits by those the connector delivered and brings the price history in line.
   *
   * @param security           the security the splits were read for
   * @param securitysplitsRead the splits delivered by the connector
   * @param requestedSplitdate The date of this split is the most recent and comes from the split calendar. It can be
   *                           Null if it does not come from a split calendar.
   * @param checkHistory       false when the caller reloads the history itself
   * @throws Exception
   */
  private void updateSplitData(Security security, List<Securitysplit> securitysplitsRead, LocalDate requestedSplitdate,
      boolean checkHistory) throws Exception {
    // A transaction of its own after the connector call: the lock is held only for the replacement, and the splits are
    // read as recent as the lock although the calling task has begun its transaction before the call
    TransactionTemplate transaction = new TransactionTemplate(transactionManager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    ReplacedSplits replaced = transaction
        .execute(_ -> replaceConnectorSplits(security.getIdSecuritycurrency(), securitysplitsRead));

    if (!checkHistory || requestedSplitdate != null && replaced.omittedEventDates().contains(requestedSplitdate)) {
      return;
    }
    Optional<LocalDate> youngestSplitDate = replaced.created().stream().map(Securitysplit::getSplitDate)
        .max(LocalDate::compareTo);
    if (requestedSplitdate == null
        || !youngestSplitDate.isEmpty() && youngestSplitDate.get().isEqual(requestedSplitdate)) {
      // The requested split could be read via the connector or there is no requested
      // split.
      historicalDataUpdateWhenAdjusted(security, replaced.kept(), youngestSplitDate, !replaced.created().isEmpty(),
          requestedSplitdate != null);
    } else {
      // The expected split is not yet mapped via the connector.
      if (ChronoUnit.DAYS.between(requestedSplitdate,
          LocalDate.now()) <= GlobalConstants.MAX_DAYS_FOR_SECURITY_IS_REFLECTING_SPLIT) {
        var taskDataChange = new TaskDataChange(TaskTypeExtended.SECURITY_SPLIT_UPDATE_FOR_SECURITY,
            TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now().plusDays(1), security.getIdSecuritycurrency(),
            Security.class.getSimpleName());
        taskDataChange.setOldValueString(UpdateSplitForSecurityTask.formatRequestedSplitDate(requestedSplitdate));
        taskDataChangeJpaRepository.save(taskDataChange);
      }
    }
  }

  /**
   * Result of replacing the connector-created splits.
   *
   * @param kept              the splits that count as delivered by the connector
   * @param created           the splits newly stored
   * @param omittedEventDates dates of delivered splits left out because they express a recorded ISIN change
   */
  private record ReplacedSplits(List<Securitysplit> kept, List<Securitysplit> created,
      Set<LocalDate> omittedEventDates) {
  }

  private ReplacedSplits replaceConnectorSplits(Integer idSecuritycurrency, List<Securitysplit> securitysplitsRead) {
    Security security = securityJpaRepository.findByIdForSecurityAction(idSecuritycurrency).orElseThrow();
    List<Securitysplit> stored = securitysplitJpaRepository
        .findByIdSecuritycurrencyOrderBySplitDateAsc(idSecuritycurrency);
    List<Securitysplit> kept = removeSplitsOfSpinOffs(security,
        removeSplitsOfPredecessor(security, securitysplitsRead));
    List<Securitysplit> beforeEvents = kept;
    kept = removeEventSplitsOfSuccessor(security, stored, keepEventSplits(security, stored, kept));

    List<Securitysplit> finalKept = kept;
    Set<LocalDate> omitted = beforeEvents.stream().map(Securitysplit::getSplitDate)
        .filter(date -> finalKept.stream().noneMatch(split -> split.getSplitDate().equals(date)))
        .collect(Collectors.toSet());
    securitysplitJpaRepository.deleteByIdSecuritycurrencyAndCreateType(idSecuritycurrency,
        CreateType.CONNECTOR_CREATED.getValue());
    List<Securitysplit> existingSplits = securitysplitJpaRepository
        .findByIdSecuritycurrencyOrderBySplitDateAsc(idSecuritycurrency);
    List<Securitysplit> created = DividendSplitsHelper.updateDividendSplitData(security, kept, existingSplits,
        this.securitysplitJpaRepository);
    List<Securitysplit> current = Stream.concat(existingSplits.stream(), created.stream()).toList();
    if (!sameSplits(stored, current)) {
      DividendSplitsHelper.queueDividendReload(security, current, taskDataChangeJpaRepository);
    }
    securityActionHintService.refresh(List.of(idSecuritycurrency));
    return new ReplacedSplits(kept, created, omitted);
  }

  /**
   * Keeps the split that expresses a recorded ISIN change of this security in the state it is stored in: a stored one
   * stays even if the connector no longer delivers it, one that is not stored is not added while a tenant has applied
   * the ISIN change. The pair of the ISIN change is booked with the units of the old security on the action date, so a
   * split that appears or disappears afterwards would leave a remainder.
   * <p>
   * Without an application the split is stored like any other. The provider adjusts the quotes of the old security for
   * it, so without the split the ISIN change would convert a price that is already converted.
   * </p>
   *
   * @param security the security the splits were read for
   * @param stored   its stored splits
   * @param read     the splits delivered by the connector
   * @return the splits to store, unchanged for a security without an ISIN change
   */
  List<Securitysplit> keepEventSplits(Security security, List<Securitysplit> stored, List<Securitysplit> read) {
    List<Securitysplit> result = read;
    for (SecurityAction isinChange : securityActionJpaRepository.findIsinChangesOf(security.getIdSecuritycurrency())) {
      List<Securitysplit> storedEvent = eventSplits(isinChange, stored);
      if (storedEvent.isEmpty() && !isApplied(isinChange)) {
        if (!eventSplits(isinChange, result).isEmpty()) {
          scheduleHoldingsRebuild(security);
        }
        continue;
      }
      Stream<Securitysplit> others = result.stream()
          .filter(split -> !SecurityActionTerms.isEventSplit(isinChange, split));
      Stream<Securitysplit> event = storedEvent.stream()
          .filter(split -> split.getCreateType() == CreateType.CONNECTOR_CREATED)
          .map(split -> new Securitysplit(split.getIdSecuritycurrency(), split.getSplitDate(), split.getFromFactor(),
              split.getToFactor(), CreateType.CONNECTOR_CREATED));
      result = Stream.concat(others, event).toList();
    }
    return result;
  }

  /**
   * Drops the connector-read splits by which a provider reports the event of an ISIN change for the successor, which
   * usually keeps the ticker of the old security. The successor is bought in the new share basis, so such a split a few
   * days after the action date would convert its units a second time. When one was stored, the holdings of the
   * successor are rebuilt.
   *
   * @param security the security the splits were read for
   * @param stored   its stored splits
   * @param read     the splits delivered by the connector
   * @return the splits to store, unchanged when the security is not the successor of an ISIN change
   */
  private List<Securitysplit> removeEventSplitsOfSuccessor(Security security, List<Securitysplit> stored,
      List<Securitysplit> read) {
    List<Securitysplit> result = read;
    for (SecurityAction isinChange : securityActionJpaRepository.findBySecurityNew_IdSecuritycurrencyAndActionType(
        security.getIdSecuritycurrency(), SecurityActionType.ISIN_CHANGE.getValue())) {
      SecurityActionTerms terms = SecurityActionTerms.of(isinChange, securitysplitJpaRepository
          .findByIdSecuritycurrencyOrderBySplitDateAsc(isinChange.getSecurityOld().getIdSecuritycurrency()));
      result = result.stream().filter(split -> !terms.isRepeatedBySuccessorSplit(isinChange, split)).toList();
      if (stored.stream().anyMatch(split -> split.getCreateType() == CreateType.CONNECTOR_CREATED
          && terms.isRepeatedBySuccessorSplit(isinChange, split))) {
        scheduleHoldingsRebuild(security);
      }
    }
    return result;
  }

  /** Rebuilds the holdings after the commit, because a split that appears or disappears converts older units anew. */
  private void scheduleHoldingsRebuild(Security security) {
    taskDataChangeJpaRepository
        .save(new TaskDataChange(TaskTypeExtended.HOLDINGS_SECURITY_REBUILD, TaskDataExecPriority.PRIO_NORMAL,
            LocalDateTime.now().plusMinutes(1), security.getIdSecuritycurrency(), Security.class.getSimpleName()));
  }

  /**
   * Drops the connector-read splits that belong to the predecessor of an ISIN change.
   * <p>
   * The successor of a {@link grafioschtrader.entities.SecurityAction} normally keeps the ticker symbol of the old
   * instrument, so the split connector reports the very corporate event that triggered the ISIN change — and every
   * older one — for the new security as well. Its own price history only starts at the change, therefore a split dated
   * at or before its oldest quote never shaped that history; keeping it would convert the transactions generated by the
   * ISIN change a second time, on top of the From/To factor of the action.
   * </p>
   * <p>
   * The filter is restricted to successors of an ISIN change on purpose. For an ordinary security whose connector
   * delivers a shorter history than the transactions of a tenant reach back, an old split still applies correctly.
   * </p>
   *
   * @param security           the security the splits were read for
   * @param securitysplitsRead the splits delivered by the connector
   * @return the splits to keep, unchanged when the security is not the successor of an ISIN change or has no history
   *         yet
   */
  private List<Securitysplit> removeSplitsOfPredecessor(Security security, List<Securitysplit> securitysplitsRead) {
    if (securitysplitsRead.isEmpty()
        || !securityActionJpaRepository.isIsinChangeSuccessor(security.getIdSecuritycurrency())) {
      return securitysplitsRead;
    }
    LocalDate oldestQuoteDate = historyquoteJpaRepository
        .getMinMaxDateByIdSecuritycurrencyIds(List.of(security.getIdSecuritycurrency())).stream().findFirst()
        .map(IMinMaxDateHistoryquote::getMinDate).orElse(null);
    return oldestQuoteDate == null ? securitysplitsRead
        : securitysplitsRead.stream().filter(ss -> ss.getSplitDate().isAfter(oldestQuoteDate)).toList();
  }

  /**
   * Drops the connector-read splits by which a data provider expresses a recorded spin-off of this parent.
   * <p>
   * Yahoo and EODHD often publish a spin-off as a split of the parent on its ex-date. Stored, such a split would
   * multiply every parent unit bought before that date and keep the child's value inside the parent, so with the legs
   * of the spin-off the child would count twice. A split is dropped only when it falls exactly on the action date of a
   * recorded spin-off; stock dividends and real splits have factors of the same shape and are never recognised by their
   * factor. The factor of the dropped split is kept on the action, null when no read split falls on its date. The
   * connector-read splits all carry {@code CONNECTOR_CREATED}; a split entered by a user is not part of the list and
   * therefore stays.
   * </p>
   *
   * @param security           the security the splits were read for
   * @param securitysplitsRead the splits delivered by the connector
   * @return the splits to keep
   */
  List<Securitysplit> removeSplitsOfSpinOffs(Security security, List<Securitysplit> securitysplitsRead) {
    List<SecurityAction> spinOffs = securityActionJpaRepository.findSpinOffsOfParent(security.getIdSecuritycurrency());
    if (spinOffs.isEmpty()) {
      return securitysplitsRead;
    }
    List<Securitysplit> kept = new ArrayList<>(securitysplitsRead);
    for (SecurityAction spinOff : spinOffs) {
      Optional<Securitysplit> providerSplit = securitysplitsRead.stream()
          .filter(split -> split.getSplitDate().equals(spinOff.getActionDate())).findFirst();
      kept.removeIf(split -> split.getSplitDate().equals(spinOff.getActionDate()));
      Double factor = providerSplit.map(Securitysplit::getFactor).orElse(null);
      if (!Objects.equals(factor, spinOff.getProviderSplitFactor())) {
        spinOff.setProviderSplitFactor(factor);
        securityActionJpaRepository.save(spinOff);
      }
    }
    return kept;
  }

  @Override
  public void historicalDataUpdateWhenAdjusted(Security security, List<Securitysplit> securitysplits,
      Optional<LocalDate> youngestSplitDate, boolean requireHoldingBuild, boolean originSplitCalendar)
      throws Exception {
    SplitAdjustedHistoryquotesResult sahr = securityJpaRepository.isLatestSplitHistoryquotePossibleAdjusted(security,
        securitysplits);

    log.info("SplitAdjust: {}, Full load timestamp: {}, Next attempt: {}", sahr.sah, security.getFullLoadTimestamp(),
        sahr.addDaysForNextAttempt);
    if (sahr.sah == SplitAdjustedHistoryquotes.ADJUSTED_NOT_LOADED
        || (!youngestSplitDate.isEmpty() && !originSplitCalendar && security.getFullLoadTimestamp() != null
            && youngestSplitDate.get().isAfter(security.getFullLoadTimestamp().toLocalDate()))) {
      // The historical price data must be reloaded if the most recent split date is
      // more recent than the last complete load of this historical data.
      if (youngestSplitDate.isEmpty()) {
        log.info("Full load timestamp: {}", security.getFullLoadTimestamp());
      } else {
        log.info("Youngest Split-Date: {}, Full load timestamp: {}", youngestSplitDate.get(),
            security.getFullLoadTimestamp());
      }
      securityJpaRepository.reloadAsyncFullHistoryquote(security);
      rebuildHoldingsAfterSplit(security, requireHoldingBuild);
    } else if (sahr.sah == SplitAdjustedHistoryquotes.ADJUSTED_WITH_CONNECTOR) {
      // Nothing to load and nothing to wait for, but the holdings still have to follow the split
      rebuildHoldingsAfterSplit(security, requireHoldingBuild);
    } else if (security.getFullLoadTimestamp() != null && sahr.addDaysForNextAttempt != null
        && !isAdjustmentCheckWaiting(security)) {
      // The historical price data does not yet reflect the split, so repeat the
      // process in the future.
      taskDataChangeJpaRepository
          .save(new TaskDataChange(TaskTypeExtended.CHECK_RELOAD_SECURITY_ADJUSTED_HISTORICAL_PRICES,
              TaskDataExecPriority.PRIO_LOW, LocalDateTime.now().plusDays(sahr.addDaysForNextAttempt),
              security.getIdSecuritycurrency(), Security.class.getSimpleName()));
    }
  }

  private void rebuildHoldingsAfterSplit(Security security, boolean requireHoldingBuild) {
    if (requireHoldingBuild) {
      taskDataChangeJpaRepository
          .save(new TaskDataChange(TaskTypeExtended.HOLDINGS_SECURITY_REBUILD, TaskDataExecPriority.PRIO_NORMAL,
              LocalDateTime.now(), security.getIdSecuritycurrency(), Security.class.getSimpleName()));
    }
  }

  /** Each check plans its own successor, so a second one for the same security would run beside it for weeks. */
  private boolean isAdjustmentCheckWaiting(Security security) {
    return taskDataChangeJpaRepository.existsByIdTaskAndIdEntityAndProgressStateType(
        TaskTypeExtended.CHECK_RELOAD_SECURITY_ADJUSTED_HISTORICAL_PRICES.getValue(), security.getIdSecuritycurrency(),
        ProgressStateType.PROG_WAITING.getValue());
  }

}
