package grafioschtrader.task.exec;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.BaseConstants;
import grafiosch.entities.GNet;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.entities.UserEntityChangeCount;
import grafiosch.entities.UserEntityChangeCount.UserEntityChangeCountId;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.repository.UserEntityChangeCountJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.service.EntityLimitService;
import grafiosch.service.UserService;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafiosch.types.OperationType;
import grafioschtrader.GlobalConstants;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.GTNetSecurityImpGap;
import grafioschtrader.entities.GTNetSecurityImpHead;
import grafioschtrader.entities.GTNetSecurityImpPos;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.gtnet.GTNetSecurityLookupService;
import grafioschtrader.gtnet.ImportSecurityMatcher;
import grafioschtrader.gtnet.model.ConnectorHint;
import grafioschtrader.gtnet.model.ConnectorHint.ConnectorCapability;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.gtnet.model.SplitGtnetDTO;
import grafioschtrader.gtnet.model.msg.HistoryquoteCoverageResponseMsg;
import grafioschtrader.repository.AssetclassJpaRepository;
import grafioschtrader.repository.DividendSplitsHelper;
import grafioschtrader.repository.GTNetSecurityImpGapJpaRepository;
import grafioschtrader.repository.GTNetSecurityImpHeadJpaRepository;
import grafioschtrader.repository.GTNetSecurityImpPosJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.ImportTransactionPosJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.StockexchangeJpaRepository;
import grafioschtrader.service.GTNetHistoricalImportService;
import grafioschtrader.service.GTNetHistoricalImportService.PeerSelection;
import grafioschtrader.types.DistributionFrequency;
import grafioschtrader.types.GapCodeType;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Background task that imports securities from GTNet peers for positions in a GTNetSecurityImpHead batch.
 *
 * For each position without a linked security, this task:
 * <ol>
 * <li>Queries GTNet peers using batch lookup</li>
 * <li>Selects the best match from results using a scoring algorithm; with an ISIN only results of this ISIN count</li>
 * <li>Either links an existing local security or creates a new one</li>
 * <li>Updates the GTNetSecurityImpPos with the security reference</li>
 * <li>When triggered from transaction import context, also assigns the security to matching ImportTransactionPos
 * entries (identified by ISIN or ticker symbol)</li>
 * </ol>
 *
 * After security creation, this task immediately imports historical price data:
 * <ol>
 * <li>Queries GTNet peers for coverage metadata (message code 85) to find peer with longest history</li>
 * <li>Fetches historical prices from the selected peer (message code 80)</li>
 * <li>Falls back to connector if no GTNet peer has data</li>
 * <li>Takes over the splits the peer delivered with the metadata, as far as they fit the loaded prices</li>
 * <li>Queues the load of the dividends, and that of the splits when the peer could not settle them. Both run as jobs of
 * their own after this one</li>
 * </ol>
 *
 * The user who started the import is charged with the limits but does not become the creator of the securities, because
 * any user can run the import and would otherwise own instruments that everybody uses. They belong to the main
 * administrator, or to the system user when there is none.
 *
 * @see TaskTypeExtended#GTNET_SECURITY_IMPORT_POSITIONS
 * @see GTNetHistoricalImportService for the historical import orchestration
 */
@Component
public class GTNetSecurityImportTask implements ITask {

  private static final Logger log = LoggerFactory.getLogger(GTNetSecurityImportTask.class);

  @Autowired
  private EntityLimitService entityLimitService;

  @Autowired
  private GTNetSecurityImpHeadJpaRepository gtNetSecurityImpHeadJpaRepository;

  @Autowired
  private GTNetSecurityImpPosJpaRepository gtNetSecurityImpPosJpaRepository;

  @Autowired
  private GTNetSecurityImpGapJpaRepository gtNetSecurityImpGapJpaRepository;

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private GTNetSecurityLookupService gtNetSecurityLookupService;

  @Autowired
  private ImportSecurityMatcher importSecurityMatcher;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private AssetclassJpaRepository assetclassJpaRepository;

  @Autowired
  private StockexchangeJpaRepository stockexchangeJpaRepository;

  @Autowired
  private UserJpaRepository userJpaRepository;

  @Autowired
  private UserService userService;

  @Autowired
  private UserEntityChangeCountJpaRepository userEntityChangeCountJpaRepository;

  @Autowired
  private ImportTransactionPosJpaRepository importTransactionPosJpaRepository;

  @Autowired
  private GTNetHistoricalImportService gtNetHistoricalImportService;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private SecuritysplitJpaRepository securitysplitJpaRepository;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  private static final String ENTITY_NAME_GTNET_SECURITY_IMPORT = LimitKeyConfig.ENTITY_NAME_GTNET_SECURITY_IMPORT;

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.GTNET_SECURITY_IMPORT_POSITIONS;
  }

  @Override
  public List<String> getAllowedEntities() {
    return Arrays.asList(GTNetSecurityImpHead.class.getSimpleName());
  }

  @Override
  @Transactional
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    Integer idHead = taskDataChange.getIdEntity();
    log.info("Starting GTNet security import for head ID: {}", idHead);

    ImportContext ctx = buildImportContext(taskDataChange);

    GTNetSecurityImpHead head = gtNetSecurityImpHeadJpaRepository.findById(idHead).orElse(null);
    if (head == null) {
      log.error("GTNetSecurityImpHead not found for ID: {}", idHead);
      return;
    }

    List<GTNetSecurityImpPos> positions = gtNetSecurityImpPosJpaRepository
        .findByIdGtNetSecurityImpHeadAndSecurityIsNull(idHead);

    if (positions.isEmpty()) {
      log.info("No unmatched positions found for head ID: {}", idHead);
      return;
    }

    log.info("Processing {} unmatched positions", positions.size());

    Map<Integer, List<SecurityGtnetLookupDTO>> lookupResults = gtNetSecurityLookupService
        .lookupSecuritiesBatch(positions);

    int[] counters = { 0, 0, 0, 0 }; // created, linked, failed, processed
    List<NewSecurity> newSecurities = new ArrayList<>();

    try {
      for (GTNetSecurityImpPos pos : positions) {
        counters[3]++;
        processPosition(pos, lookupResults, head, ctx, counters, positions.size(), newSecurities);
      }
    } finally {
      // Also when a limit stops the import, because the securities created until then are kept
      log.info("GTNet security import ended for head {}: {} created, {} linked, {} failed", idHead, counters[0],
          counters[1], counters[2]);
      loadDataOfNewSecurities(newSecurities);
    }
  }

  /**
   * Loads the prices of the created securities, takes over their splits and queues the jobs for the rest.
   */
  private void loadDataOfNewSecurities(List<NewSecurity> newSecurities) {
    processHistoricalImports(newSecurities.stream().map(NewSecurity::pos).toList());
    for (NewSecurity newSecurity : newSecurities) {
      loadSplitsAndDividends(newSecurity.pos().getSecurity(), newSecurity.splits());
    }
  }

  /**
   * Takes over the splits of the peer and queues the jobs for the dividends and, where the peer does not settle them,
   * for the splits. That is the case when the peer does not know the splits, when its own split connector fails, when
   * one of its splits does not fit the loaded prices, and shortly after a split, when the prices may not be adjusted
   * yet.
   *
   * @param security the created security with its loaded prices
   * @param peer     the splits of the peer
   */
  void loadSplitsAndDividends(Security security, PeerSplits peer) {
    boolean settled = securitysplitJpaRepository.takeOverSplitsOfPeer(security, peer.splits()) && peer.reliable();
    LocalDate recent = LocalDate.now().minusDays((long) GlobalConstants.MAX_DAYS_FOR_SECURITY_IS_REFLECTING_SPLIT);
    boolean recentSplit = settled && peer.splits().stream().anyMatch(split -> split.splitDate().isAfter(recent));
    DividendSplitsHelper.queueFirstLoad(security, !settled || recentSplit, taskDataChangeJpaRepository);
  }

  /**
   * Chooses the splits among the answers of the peers: those of the best match, or of another answer for the same
   * security when the best match cannot tell them reliably.
   *
   * @param answers   all usable answers for the position
   * @param bestMatch the answer the security is created from
   * @return the splits to take over
   */
  static PeerSplits splitsOf(List<SecurityGtnetLookupDTO> answers, SecurityGtnetLookupDTO bestMatch) {
    return Stream.concat(Stream.of(bestMatch), answers.stream())
        .filter(answer -> Objects.equals(answer.getIsin(), bestMatch.getIsin())
            && Objects.equals(answer.getCurrency(), bestMatch.getCurrency()))
        .map(PeerSplits::of).filter(PeerSplits::reliable).findFirst().orElseGet(() -> PeerSplits.of(bestMatch));
  }

  /**
   * The splits of a peer's answer.
   *
   * @param splits   the splits, empty when the peer had none or did not name them
   * @param reliable false when the peer did not name its splits or its own split connector fails
   */
  record PeerSplits(List<SplitGtnetDTO> splits, boolean reliable) {

    static PeerSplits of(SecurityGtnetLookupDTO answer) {
      return answer.getSplits() == null ? new PeerSplits(List.of(), false)
          : new PeerSplits(answer.getSplits(), answer.getRetrySplitLoad() == null || answer.getRetrySplitLoad() == 0);
    }
  }

  /** A position with the security created for it and the splits its peers named. */
  private record NewSecurity(GTNetSecurityImpPos pos, PeerSplits splits) {
  }

  /**
   * Builds the import context from task parameters.
   */
  private ImportContext buildImportContext(TaskDataChange taskDataChange) {
    ImportContext ctx = new ImportContext();

    if (taskDataChange.getOldValueNumber() != null) {
      ctx.idUser = taskDataChange.getOldValueNumber().intValue();
      ctx.user = userJpaRepository.findById(ctx.idUser).orElse(null);
      log.debug("User ID {} is charged with the limits of the import", ctx.idUser);
    }

    ctx.fromImport = taskDataChange.getOldValueString() != null && !taskDataChange.getOldValueString().isEmpty();

    if (ctx.fromImport) {
      log.info("Import context detected (idTransactionHead={}), will auto-update matching ImportTransactionPos entries",
          taskDataChange.getOldValueString());
    }

    return ctx;
  }

  /**
   * Processes a single position: finds matches, links or creates security.
   *
   * @param pos            the position to process
   * @param lookupResults  batch lookup results keyed by position ID
   * @param head           the import head containing tenant info
   * @param ctx            the import context with user and flags
   * @param counters       array of [created, linked, failed, processed]
   * @param totalPositions total number of positions for limit calculation
   * @param newSecurities  the created securities, whose prices, splits and dividends are still to be loaded
   */
  private void processPosition(GTNetSecurityImpPos pos, Map<Integer, List<SecurityGtnetLookupDTO>> lookupResults,
      GTNetSecurityImpHead head, ImportContext ctx, int[] counters, int totalPositions, List<NewSecurity> newSecurities)
      throws TaskBackgroundException {
    try {
      gtNetSecurityImpGapJpaRepository.deleteByIdGtNetSecurityImpPos(pos.getIdGtNetSecurityImpPos());

      List<SecurityGtnetLookupDTO> matches = importSecurityMatcher.usableAnswers(pos,
          lookupResults.get(pos.getIdGtNetSecurityImpPos()));

      if (matches.isEmpty()) {
        log.debug("No matches found for position ID={}, ISIN={}, ticker={}", pos.getIdGtNetSecurityImpPos(),
            pos.getIsin(), pos.getTickerSymbol());
        counters[2]++;
        return;
      }

      SecurityGtnetLookupDTO bestMatch = selectBestMatch(matches);
      if (bestMatch == null) {
        log.debug("Could not select best match for position ID={}", pos.getIdGtNetSecurityImpPos());
        counters[2]++;
        return;
      }

      recordGapsForMatch(pos.getIdGtNetSecurityImpPos(), bestMatch);

      List<Security> existing = importSecurityMatcher.findLocal(pos, bestMatch, head.getIdTenant());
      if (existing.size() > 1) {
        recordAmbiguousTicker(pos.getIdGtNetSecurityImpPos(), bestMatch, existing);
        counters[2]++;
        return;
      }
      if (!existing.isEmpty()) {
        linkExistingSecurity(pos, existing.getFirst(), ctx);
        counters[1]++;
        return;
      }

      checkAndEnforceLimits(ctx, counters, totalPositions);
      createAndLinkNewSecurity(pos, bestMatch, splitsOf(matches, bestMatch), ctx, counters, newSecurities);

    } catch (TaskBackgroundException tbe) {
      throw tbe;
    } catch (Exception e) {
      log.error("Error processing position ID={}: {}", pos.getIdGtNetSecurityImpPos(), e.getMessage(), e);
      counters[2]++;
    }
  }

  /**
   * Links an existing security to a position and auto-assigns to import positions if applicable.
   */
  private void linkExistingSecurity(GTNetSecurityImpPos pos, Security security, ImportContext ctx) {
    pos.setSecurity(security);
    // Left false on purpose: the security already existed, so it keeps counting against the ordinary Security cap.
    pos.setSecurityCreatedByImport(false);
    gtNetSecurityImpPosJpaRepository.save(pos);
    log.debug("Linked existing security {} to position {}", security.getIdSecuritycurrency(),
        pos.getIdGtNetSecurityImpPos());

    if (ctx.fromImport) {
      int updated = importTransactionPosJpaRepository.assignSecurityToMatchingImportPositions(security);
      if (updated > 0) {
        log.info("Auto-assigned linked security {} to {} ImportTransactionPos entries",
            security.getIdSecuritycurrency(), updated);
      }
    }
  }

  /**
   * Enforces both budgets that bound securities created by an import, before the next one is written.
   *
   * <p>
   * There is deliberately no role test here. Which users a budget applies to is a matter of configuration: the resolver
   * picks a row written for the user, then one for the user's most privileged role, then the default row of the key,
   * and no row at all means unlimited. The former {@code isLimitedEditingUser} gate contradicted that - an
   * administrator could not bound an {@code ALLEDIT} or {@code ADMIN} account here even by writing a row.
   * </p>
   */
  private void checkAndEnforceLimits(ImportContext ctx, int[] counters, int totalPositions)
      throws TaskBackgroundException {
    if (isLimitExceeded(ctx.user)) {
      int remaining = totalPositions - counters[3];
      log.warn("Daily limit exceeded for user {}. Created: {}, Linked: {}, Remaining: {}", ctx.idUser, counters[0],
          counters[1], remaining);
      throw new TaskBackgroundException("GTNET_IMPORT_LIMIT_EXCEEDED", false);
    }
    // The lifetime cap on import created securities was registered, seeded and reported but never enforced.
    if (!entityLimitService.fitsWithinLimit(ctx.user, LimitKeyConfig.KEY_GTNET_SECURITY_IMPORT, null, 1)) {
      log.warn("Lifetime limit for import created securities reached for user {}", ctx.idUser);
      throw new TaskBackgroundException("GTNET_IMPORT_MAX_EXCEEDED", false);
    }
  }

  /**
   * Creates a new security from the DTO, links it to the position, and notes it for loading its data.
   */
  private void createAndLinkNewSecurity(GTNetSecurityImpPos pos, SecurityGtnetLookupDTO bestMatch, PeerSplits splits,
      ImportContext ctx, int[] counters, List<NewSecurity> newSecurities) {
    Security newSecurity = createSecurityFromDTO(bestMatch);

    if (newSecurity != null) {
      pos.setSecurity(newSecurity);
      // Marks the security as created by this import rather than merely matched by it, which is what separates the
      // GTNetSecurityImport lifetime cap from the ordinary Security cap.
      pos.setSecurityCreatedByImport(true);
      gtNetSecurityImpPosJpaRepository.save(pos);
      log.debug("Created and linked new security {} to position {}", newSecurity.getIdSecuritycurrency(),
          pos.getIdGtNetSecurityImpPos());
      counters[0]++;

      newSecurities.add(new NewSecurity(pos, splits));

      if (ctx.idUser != null) {
        logSecurityCreation(ctx.idUser);
      }

      if (ctx.fromImport) {
        int updated = importTransactionPosJpaRepository.assignSecurityToMatchingImportPositions(newSecurity);
        if (updated > 0) {
          log.info("Auto-assigned created security {} to {} ImportTransactionPos entries",
              newSecurity.getIdSecuritycurrency(), updated);
        }
      }
    } else {
      log.warn("Failed to create security for position ID={}", pos.getIdGtNetSecurityImpPos());
      counters[2]++;
    }
  }

  /**
   * Holds context information for an import operation.
   */
  private static class ImportContext {
    Integer idUser;
    User user;
    boolean fromImport;
  }

  /**
   * Selects the best matching DTO from lookup results using a scoring algorithm.
   *
   * Scoring criteria (highest score wins):
   * <ul>
   * <li>Connector match score: 0-4 points (one for each matched connector type)</li>
   * <li>Asset class match type: EXACT=3, SIMILAR and SCHEME_MATCH=2, PARTIAL=1</li>
   * <li>Stock exchange MIC presence: +1 point if MIC is available</li>
   * </ul>
   *
   * @param results list of matching DTOs from peer lookup
   * @return the best matching DTO, or null if list is empty
   */
  private SecurityGtnetLookupDTO selectBestMatch(List<SecurityGtnetLookupDTO> results) {
    return results.stream().max(Comparator.comparingInt(this::calculateMatchScore)).orElse(null);
  }

  /**
   * Calculates the match score for a DTO to determine best match.
   */
  private int calculateMatchScore(SecurityGtnetLookupDTO dto) {
    int score = 0;

    // Connector match score (0-4)
    if (dto.getConnectorMatchScore() != null) {
      score += dto.getConnectorMatchScore();
    }

    // Asset class match type
    String matchType = dto.getAssetClassMatchType();
    if ("EXACT".equals(matchType)) {
      score += 3;
    } else if ("SIMILAR".equals(matchType) || "SCHEME_MATCH".equals(matchType)) {
      score += 2;
    } else if ("PARTIAL".equals(matchType)) {
      score += 1;
    }

    // Stock exchange MIC presence
    if (dto.getStockexchangeMic() != null && !dto.getStockexchangeMic().isEmpty()) {
      score += 1;
    }

    return score;
  }

  /**
   * Creates a new public security from the GTNet lookup DTO. The creator is set after the insert, because the audit of
   * a background task always inserts the system user.
   *
   * @param dto the lookup result DTO containing security metadata
   * @return the created and persisted Security, or null if required data is missing
   */
  Security createSecurityFromDTO(SecurityGtnetLookupDTO dto) {
    Assetclass assetclass = findOrCreateAssetclass(dto);
    if (assetclass == null) {
      log.warn("Could not find asset class for security {}", dto.getIsin());
      return null;
    }

    Stockexchange stockexchange = findStockexchange(dto);
    if (stockexchange == null) {
      log.warn("Could not find stock exchange for security {}", dto.getIsin());
      return null;
    }

    Security security = new Security();
    security.setName(dto.getName());
    security.setIsin(dto.getIsin());
    security.setTickerSymbol(dto.getTickerSymbol());
    security.setCurrency(dto.getCurrency());
    security.setAssetClass(assetclass);
    security.setStockexchange(stockexchange);

    applyConnectorSettings(security, dto);
    applyOptionalProperties(security, dto);

    Security created = securityJpaRepository.save(security);
    created.setCreatedBy(userService.findMainAdmin().map(User::getIdUser).orElse(BaseConstants.SYSTEM_ID_USER));
    return securityJpaRepository.save(created);
  }

  /**
   * Applies connector settings from DTO to security.
   */
  private void applyConnectorSettings(Security security, SecurityGtnetLookupDTO dto) {
    if (dto.getMatchedHistoryConnector() != null) {
      security.setIdConnectorHistory(dto.getMatchedHistoryConnector());
      security.setUrlHistoryExtend(dto.getMatchedHistoryUrlExtension());
    }
    if (dto.getMatchedIntraConnector() != null) {
      security.setIdConnectorIntra(dto.getMatchedIntraConnector());
      security.setUrlIntraExtend(dto.getMatchedIntraUrlExtension());
    }
    if (dto.getMatchedDividendConnector() != null) {
      security.setIdConnectorDividend(dto.getMatchedDividendConnector());
      security.setUrlDividendExtend(dto.getMatchedDividendUrlExtension());
    }
    if (dto.getMatchedSplitConnector() != null) {
      security.setIdConnectorSplit(dto.getMatchedSplitConnector());
      security.setUrlSplitExtend(dto.getMatchedSplitUrlExtension());
    }
  }

  /**
   * Applies optional properties and dates from DTO to security.
   */
  private void applyOptionalProperties(Security security, SecurityGtnetLookupDTO dto) {
    security.setDenomination(dto.getDenomination());
    security.setProductLink(dto.getProductLink());
    security.setStockexchangeLink(dto.getStockexchangeLink());
    security.setLeverageFactor(dto.getLeverageFactor() != null ? dto.getLeverageFactor() : 1.0f);
    security.setDistributionFrequency(
        dto.getDistributionFrequency() != null ? dto.getDistributionFrequency() : DistributionFrequency.DF_NONE);
    security.setActiveFromDate(dto.getActiveFromDate() != null ? dto.getActiveFromDate() : LocalDate.now());
    security.setActiveToDate(dto.getActiveToDate() != null ? dto.getActiveToDate() : LocalDate.of(2099, 12, 31));
  }

  /**
   * Finds a matching local asset class using the matched ID from the DTO, or falls back to finding by category type and
   * special investment instrument.
   */
  private Assetclass findOrCreateAssetclass(SecurityGtnetLookupDTO dto) {
    // Use matched asset class ID if available
    if (dto.getMatchedAssetClassId() != null) {
      return assetclassJpaRepository.findById(dto.getMatchedAssetClassId()).orElse(null);
    }

    // Fallback: find by category type and special investment instrument
    if (dto.getCategoryType() != null && dto.getSpecialInvestmentInstrument() != null) {
      List<Assetclass> candidates = assetclassJpaRepository.findByCategoryTypeAndSpecialInvestmentInstrument(
          dto.getCategoryType().getValue(), dto.getSpecialInvestmentInstrument().getValue());
      if (!candidates.isEmpty()) {
        return candidates.get(0);
      }
    }

    return null;
  }

  /**
   * Finds a matching stock exchange by MIC code, then by name. Falls back to the first available stock exchange if no
   * match found.
   */
  private Stockexchange findStockexchange(SecurityGtnetLookupDTO dto) {
    // Try MIC code first
    if (dto.getStockexchangeMic() != null && !dto.getStockexchangeMic().isEmpty()) {
      Stockexchange found = stockexchangeJpaRepository.findByMic(dto.getStockexchangeMic()).orElse(null);
      if (found != null) {
        return found;
      }
    }

    // Try name
    if (dto.getStockexchangeName() != null && !dto.getStockexchangeName().isEmpty()) {
      Stockexchange found = stockexchangeJpaRepository.findByName(dto.getStockexchangeName());
      if (found != null) {
        return found;
      }
    }

    // Fallback to first available stock exchange (should not normally happen)
    List<Stockexchange> all = stockexchangeJpaRepository.findAllByOrderByNameAsc();
    return all.isEmpty() ? null : all.get(0);
  }

  /**
   * Checks whether the user has reached today's budget for GTNet security imports. Applies to whichever users an
   * {@code entity_limit} row is configured for; no row at all means unlimited.
   *
   * @param user the user performing the import, may be {@code null} in a context without one
   * @return true if the budget is exhausted and no more securities may be created
   */
  private boolean isLimitExceeded(User user) {
    if (user == null) {
      return false;
    }
    Optional<Integer> limitOpt = entityLimitService.resolve(user, LimitKeyConfig.KEY_DAY_GTNET_SECURITY_IMPORT);
    // No configured row means unlimited, which is why returning false here is still correct.
    return limitOpt.isPresent() && userEntityChangeCountJpaRepository.getCudTransactionCount(user.getIdUser(),
        ENTITY_NAME_GTNET_SECURITY_IMPORT) >= limitOpt.get();
  }

  /**
   * Logs a security creation operation for daily limit tracking.
   *
   * @param idUser the ID of the user who created the security
   */
  private void logSecurityCreation(Integer idUser) {
    UserEntityChangeCount userEntityChangeCount = userEntityChangeCountJpaRepository
        .findById(new UserEntityChangeCountId(idUser, LocalDate.now(), ENTITY_NAME_GTNET_SECURITY_IMPORT))
        .orElse(new UserEntityChangeCount(
            new UserEntityChangeCountId(idUser, LocalDate.now(), ENTITY_NAME_GTNET_SECURITY_IMPORT)));
    userEntityChangeCount.incrementCounter(OperationType.ADD);
    userEntityChangeCountJpaRepository.save(userEntityChangeCount);
  }

  /**
   * Records gaps (mismatches) for a lookup result. Gap records document what didn't match between the remote peer's
   * data and local configuration.
   *
   * <p>
   * Gaps are recorded for:
   * <ul>
   * <li>Asset class mismatch: when the asset class match type is not EXACT, a similar label included</li>
   * <li>Connector gaps: when the remote peer has a connector hint but no local connector was matched</li>
   * </ul>
   *
   * @param idGtNetSecurityImpPos the position ID to record gaps for
   * @param dto                   the lookup result DTO containing match information
   */
  private void recordGapsForMatch(Integer idGtNetSecurityImpPos, SecurityGtnetLookupDTO dto) {
    Integer idGNet = resolveGtNetId(dto.getSourceDomain());
    if (idGNet == null) {
      log.warn("Could not resolve GTNet ID for domain: {}", dto.getSourceDomain());
      return;
    }

    List<GTNetSecurityImpGap> gaps = new ArrayList<>();

    if (dto.getMatchedAssetClassId() == null || !"EXACT".equals(dto.getAssetClassMatchType())) {
      String assetClassMessage = buildAssetClassMessage(dto);
      gaps.add(new GTNetSecurityImpGap(idGtNetSecurityImpPos, idGNet, GapCodeType.ASSET_CLASS, assetClassMessage));
      log.debug("Asset class gap for position {}: {}", idGtNetSecurityImpPos, assetClassMessage);
    }

    collectConnectorGaps(gaps, idGtNetSecurityImpPos, idGNet, dto);

    if (!gaps.isEmpty()) {
      gtNetSecurityImpGapJpaRepository.saveAll(gaps);
      log.info("Recorded {} gaps for position {}", gaps.size(), idGtNetSecurityImpPos);
    }
  }

  /** Tells which local securities share the ticker, so that the user can state the ISIN of the right one. */
  private void recordAmbiguousTicker(Integer idGtNetSecurityImpPos, SecurityGtnetLookupDTO dto,
      List<Security> candidates) {
    String message = "%s %s: %s".formatted(dto.getTickerSymbol(), dto.getCurrency(),
        candidates.stream().map(security -> Objects.requireNonNullElse(security.getIsin(), security.getName()))
            .collect(Collectors.joining(", ")));
    log.info("The ticker of position {} is ambiguous: {}", idGtNetSecurityImpPos, message);
    Integer idGNet = resolveGtNetId(dto.getSourceDomain());
    if (idGNet != null) {
      gtNetSecurityImpGapJpaRepository.save(new GTNetSecurityImpGap(idGtNetSecurityImpPos, idGNet,
          GapCodeType.TICKER_AMBIGUOUS, StringUtils.abbreviate(message, GTNetSecurityImpGap.MAX_MESSAGE_LENGTH)));
    }
  }

  /**
   * Checks connector hints and adds gaps for unmatched connectors.
   */
  private void collectConnectorGaps(List<GTNetSecurityImpGap> gaps, Integer idPos, Integer idGNet,
      SecurityGtnetLookupDTO dto) {
    if (dto.getConnectorHints() == null) {
      return;
    }
    for (ConnectorHint hint : dto.getConnectorHints()) {
      if (hint.getCapabilities() == null) {
        continue;
      }
      checkConnectorGap(gaps, idPos, idGNet, hint, ConnectorCapability.INTRADAY, dto.getMatchedIntraConnector(),
          GapCodeType.INTRADAY_CONNECTOR);
      checkConnectorGap(gaps, idPos, idGNet, hint, ConnectorCapability.HISTORY, dto.getMatchedHistoryConnector(),
          GapCodeType.HISTORY_CONNECTOR);
      checkConnectorGap(gaps, idPos, idGNet, hint, ConnectorCapability.DIVIDEND, dto.getMatchedDividendConnector(),
          GapCodeType.DIVIDEND_CONNECTOR);
      checkConnectorGap(gaps, idPos, idGNet, hint, ConnectorCapability.SPLIT, dto.getMatchedSplitConnector(),
          GapCodeType.SPLIT_CONNECTOR);
    }
  }

  /**
   * Adds a gap if the hint has the capability but no connector was matched.
   */
  private void checkConnectorGap(List<GTNetSecurityImpGap> gaps, Integer idPos, Integer idGNet, ConnectorHint hint,
      ConnectorCapability capability, String matchedConnector, GapCodeType gapCode) {
    if (hint.getCapabilities().contains(capability) && matchedConnector == null) {
      gaps.add(new GTNetSecurityImpGap(idPos, idGNet, gapCode, hint.getConnectorFamily()));
      log.debug("{} gap for position {}: {}", gapCode, idPos, hint.getConnectorFamily());
    }
  }

  /**
   * Resolves the GTNet ID from a domain name.
   *
   * @param domainRemoteName the domain name to look up
   * @return the GTNet ID, or null if not found
   */
  private Integer resolveGtNetId(String domainRemoteName) {
    if (domainRemoteName == null || domainRemoteName.isBlank()) {
      return null;
    }
    GNet gnet = gnetJpaRepository.findByDomainRemoteName(domainRemoteName);
    return gnet != null ? gnet.getIdGNet() : null;
  }

  /**
   * Builds a human-readable message describing the expected asset class configuration.
   *
   * @param dto the lookup result DTO
   * @return a message in format "categoryType / subCategory / specialInvestmentInstrument"
   */
  private String buildAssetClassMessage(SecurityGtnetLookupDTO dto) {
    StringBuilder sb = new StringBuilder();

    // Category type
    if (dto.getCategoryType() != null) {
      sb.append(dto.getCategoryType().name());
    } else {
      sb.append("?");
    }
    sb.append(" / ");

    // Sub-category (use English if available)
    if (dto.getSubCategoryNLS() != null && !dto.getSubCategoryNLS().isEmpty()) {
      String subCategory = dto.getSubCategoryNLS().get("en");
      if (subCategory == null) {
        subCategory = dto.getSubCategoryNLS().values().iterator().next();
      }
      sb.append(subCategory);
    } else {
      sb.append("?");
    }
    sb.append(" / ");

    // Special investment instrument
    if (dto.getSpecialInvestmentInstrument() != null) {
      sb.append(dto.getSpecialInvestmentInstrument().name());
    } else {
      sb.append("?");
    }

    return sb.toString();
  }

  /**
   * Processes historical price data import for newly created securities.
   *
   * For each position with a newly created security:
   * <ol>
   * <li>Queries all eligible GTNet peers for coverage metadata (message code 85)</li>
   * <li>Selects the peer with the most historical prices</li>
   * <li>Fetches historical data from the selected peer (message code 80)</li>
   * <li>Falls back to connector if no GTNet peer has data</li>
   * </ol>
   *
   * @param pendingPositions list of positions with newly created securities needing historical data
   */
  private void processHistoricalImports(List<GTNetSecurityImpPos> pendingPositions) {
    if (pendingPositions.isEmpty()) {
      return;
    }

    log.info("Starting historical import for {} newly created securities", pendingPositions.size());

    // Collect all securities needing historical data
    List<Security> securities = pendingPositions.stream().filter(p -> p.getSecurity() != null)
        .map(GTNetSecurityImpPos::getSecurity).toList();

    if (securities.isEmpty()) {
      return;
    }

    // Query all eligible peers for coverage metadata
    Map<GNet, HistoryquoteCoverageResponseMsg> coverageByPeer = gtNetHistoricalImportService
        .queryCoverageFromPeers(securities);

    int gtnetLoaded = 0;
    int connectorLoaded = 0;
    int failed = 0;

    // Process each position
    for (GTNetSecurityImpPos pos : pendingPositions) {
      Security security = pos.getSecurity();
      if (security == null) {
        continue;
      }

      try {
        // Select best peer for this security
        PeerSelection bestPeer = gtNetHistoricalImportService.selectBestPeer(coverageByPeer, security.getIsin(),
            security.getCurrency());

        if (bestPeer != null) {
          // Fetch historical data from selected GTNet peer
          List<Historyquote> quotes = gtNetHistoricalImportService.fetchFromPeer(bestPeer.peer, security,
              bestPeer.minDate, bestPeer.maxDate);

          if (!quotes.isEmpty()) {
            historyquoteJpaRepository.saveAll(quotes);
            markFullyLoaded(security);
            gtnetLoaded++;
            log.debug("Loaded {} historyquotes from GTNet for security {}", quotes.size(),
                security.getIdSecuritycurrency());
            continue;
          }
        }

        // Fallback to connector
        if (gtNetHistoricalImportService.fallbackToConnector(security)) {
          markFullyLoaded(security);
          connectorLoaded++;
          log.debug("Loaded historyquotes via connector fallback for security {}", security.getIdSecuritycurrency());
        } else {
          failed++;
          log.debug("Failed to load historyquotes for security {}", security.getIdSecuritycurrency());
        }

      } catch (Exception e) {
        log.warn("Error importing historical data for security {}: {}", security.getIdSecuritycurrency(),
            e.getMessage());
        failed++;
      }
    }

    log.info("Historical import completed: {} from GTNet, {} from connector, {} failed", gtnetLoaded, connectorLoaded,
        failed);
  }

  /** The split job waits for a provider to reflect a recent split only when the time of the full load is known. */
  private void markFullyLoaded(Security security) {
    security.setFullLoadTimestamp(LocalDateTime.now());
    securityJpaRepository.save(security);
  }
}
