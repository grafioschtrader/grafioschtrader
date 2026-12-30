package grafioschtrader.defect;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import grafiosch.BaseConstants;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.defect.ConnectorCorrection.NewListing;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.SecuritycurrencyConnectorProposal;
import grafioschtrader.repository.SecuritycurrencyConnectorProposalJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.DefectCause;
import grafioschtrader.types.TaskTypeExtended;
import tools.jackson.databind.ObjectMapper;

/**
 * Offers corrections for all currency pairs and public securities with a defective history, intraday or dividend
 * connector, so that many of them can be corrected in one go. {@link ConnectorSearchService} searches them in the
 * background and keeps the ordered result; nothing changes an instrument. The user takes the corrections over through
 * the normal save of the instrument.
 *
 * <p>
 * A private security is left out, because its ISIN must not leave the installation without the action of its owner. For
 * a currency pair only the connectors are searched: it never ends, and the other instances are not asked about it.
 * </p>
 */
@Service
public class ConnectorProposalService {

  /** The connectors of an older search are no longer shown. */
  static final int VALID_DAYS = 30;

  private static final List<DefectField> PRICE_FIELDS = List.of(DefectField.ID_CONNECTOR_HISTORY,
      DefectField.ID_CONNECTOR_INTRA);
  private static final List<DefectField> ALL_FIELDS = List.of(DefectField.ID_CONNECTOR_HISTORY,
      DefectField.ID_CONNECTOR_INTRA, DefectField.ID_CONNECTOR_DIVIDEND);

  private static final Logger log = LoggerFactory.getLogger(ConnectorProposalService.class);
  private static final TaskTypeExtended TASK_TYPE = TaskTypeExtended.DEFECT_CONNECTOR_SEARCH;

  private final SecuritycurrencyDefectService defectService;
  private final DefectSolutionService solutionService;
  private final StateOptionService stateOptionService;
  private final SecuritycurrencyDefectJpaRepository defects;
  private final SecuritycurrencyConnectorProposalJpaRepository proposals;
  private final TaskDataChangeJpaRepository tasks;
  private final ObjectMapper objectMapper;

  public ConnectorProposalService(SecuritycurrencyDefectService defectService, DefectSolutionService solutionService,
      StateOptionService stateOptionService, SecuritycurrencyDefectJpaRepository defects,
      SecuritycurrencyConnectorProposalJpaRepository proposals, TaskDataChangeJpaRepository tasks,
      ObjectMapper objectMapper) {
    this.defectService = defectService;
    this.solutionService = solutionService;
    this.stateOptionService = stateOptionService;
    this.defects = defects;
    this.proposals = proposals;
    this.tasks = tasks;
    this.objectMapper = objectMapper;
  }

  // ---- view

  /**
   * Lists the defective connectors of the public securities and currency pairs with the connectors the last search
   * found, and for an administrator the securities among them that can end.
   *
   * @param user the caller, whose rights decide whether a save creates a change request
   * @return the rows, one without options when the instrument has not been searched or nothing was found
   */
  public ConnectorProposals getProposals(User user) {
    Map<Securitycurrency<?>, List<InstrumentDefect>> defective = defectService.publicConnectorDefects(null);
    Corrections found = corrections(user, defective);
    List<ConnectorProposalRow> rows = new ArrayList<>();
    List<SecurityProposalRow<EndOption>> ends = new ArrayList<>();
    List<SecurityProposalRow<ListingOption>> listings = new ArrayList<>();
    List<SecurityProposalRow<NoPriceOption>> noPrices = new ArrayList<>();
    defective.forEach((instrument, ofInstrument) -> {
      boolean changeRequest = !UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, instrument);
      ofInstrument.forEach(defect -> rows.add(toRow(instrument, defect, found, changeRequest)));
      if (instrument instanceof Security security) {
        Integer id = security.getIdSecuritycurrency();
        List<EndOption> endOptions = found.ends().getOrDefault(id, List.of());
        StateOptions states = found.statesOf(id);
        addRow(ends, security, ofInstrument, found, EndOption.isRecommended(endOptions), ALL_FIELDS, endOptions);
        addRow(listings, security, ofInstrument, found, found.preferred(id) == DefectSolutionKind.LISTING, PRICE_FIELDS,
            states.listings());
        addRow(noPrices, security, ofInstrument, found, found.isNoPriceRecommended(id), PRICE_FIELDS,
            states.noPrices());
      }
    });
    return new ConnectorProposals(UserAccessHelper.isAdmin(user), isPending(), rows, ends, listings, noPrices);
  }

  /**
   * Adds to defective instruments how they can be repaired, as far as it is known without a new request to anybody.
   *
   * @param user   the caller; only an administrator learns of security actions and ends
   * @param groups the visible defective instruments
   */
  public void addSolutions(User user, List<InstrumentDefectGroup> groups) {
    Map<Integer, InstrumentDefectGroup> candidates = groups.stream()
        .filter(group -> !group.defects.isEmpty()
            && ("C".equals(group.dtype) || SecurityActionHintService.isEligible(group.isin, group.idTenantPrivate)))
        .collect(Collectors.toMap(group -> group.idSecuritycurrency, Function.identity()));
    if (candidates.isEmpty()) {
      return;
    }
    Set<Securitycurrency<?>> instruments = Set.copyOf(defects.findInstruments(List.copyOf(candidates.keySet())));
    Corrections found = corrections(user, instruments.stream()
        .collect(Collectors.toMap(Function.identity(), sc -> candidates.get(sc.getIdSecuritycurrency()).defects)));
    for (Securitycurrency<?> instrument : instruments) {
      InstrumentDefectGroup group = candidates.get(instrument.getIdSecuritycurrency());
      group.setSolution(solutionOf(instrument, group.defects, found));
    }
  }

  /**
   * Checks right before saving that the last search still offers the stock exchange, the marking and the distribution
   * frequency of a correction, judged by the present state of the security.
   *
   * @param user       the caller, an administrator for a stock exchange or a marking
   * @param correction the correction
   * @throws DataViolationException when one of them is not offered any more or never was
   */
  public void checkOffered(User user, ConnectorCorrection correction) {
    if (!correction.needsOffer()) {
      return;
    }
    if ((correction.listing() != null || correction.noPriceData() != null) && !UserAccessHelper.isAdmin(user)) {
      throw new SecurityException(BaseConstants.RIGHTS_SECURITY_BREACH);
    }
    Integer id = correction.idSecuritycurrency();
    StateOptions states = corrections(user, defectService.publicConnectorDefects(id)).statesOf(id);
    NewListing listing = correction.listing();
    boolean offered = (listing == null || states.listings().stream().anyMatch(option -> option.isSelectable()
        && option.mic().equals(listing.mic()) && option.history().isAddress(listing.history())
        && (option.intraday() == null ? listing.intraday() == null : option.intraday().isAddress(listing.intraday()))))
        // A marking somebody has made meanwhile stays as it is
        && (correction.noPriceData() == null || stateOptionService.isMarked(id)
            || states.noPrices().stream().anyMatch(option -> option.isOffering(correction.noPriceData())))
        && (correction.distributionFrequency() == null || states.frequencies().stream()
            .anyMatch(option -> option.frequency() == correction.distributionFrequency()));
    if (!offered) {
      throw new DataViolationException("SOLUTION", "gt.defect.offer.changed", null);
    }
  }

  /** The first of the known solutions, in the order of {@link DefectSolutionKind}. */
  private static DefectSolution solutionOf(Securitycurrency<?> instrument, List<InstrumentDefect> ofInstrument,
      Corrections found) {
    Integer id = instrument.getIdSecuritycurrency();
    DefectSolution action = found.actions().get(id);
    DefectSolutionKind preferred = found.preferred(id);
    if (preferred != null) {
      return switch (preferred) {
      case END -> new DefectSolution(preferred, null, found.ends().get(id).getFirst().activeToDate());
      case LISTING -> new DefectSolution(preferred, null, null, found.statesOf(id).listings().getFirst().mic());
      default -> action;
      };
    }
    boolean connector = ofInstrument.stream().filter(defect -> DefectField.fromColumn(defect.field).isPresent())
        .anyMatch(defect -> isRecommended(options(instrument, defect, found)));
    if (connector) {
      return new DefectSolution(DefectSolutionKind.CONNECTOR, null, null);
    }
    return found.isNoPriceRecommended(id)
        ? new DefectSolution(DefectSolutionKind.NO_PRICE_DATA, null,
            found.statesOf(id).noPrices().getFirst().noDataSince())
        : action;
  }

  /**
   * What is known about the correction of some instruments.
   *
   * @param proposals the usable results of the last search by instrument
   * @param results   the content of these results
   * @param actions   the missing security actions, empty for a caller who is no administrator
   * @param ends      the possible ends, empty for a caller who is no administrator
   * @param states    what other instances state about the securities, for a caller who is no administrator only the
   *                  distribution frequencies
   */
  private record Corrections(Map<Integer, SecuritycurrencyConnectorProposal> proposals,
      Map<Integer, ConnectorProposalResult> results, Map<Integer, DefectSolution> actions,
      Map<Integer, List<EndOption>> ends, Map<Integer, StateOptions> states) {

    StateOptions statesOf(Integer id) {
      return states.getOrDefault(id, StateOptions.NONE);
    }

    /** What repairs the instrument better than a connector, null when nothing is known. */
    DefectSolutionKind preferred(Integer id) {
      DefectSolution action = actions.get(id);
      if (action != null && action.kind() == DefectSolutionKind.SECURITY_ACTION) {
        return action.kind();
      }
      if (EndOption.isRecommended(ends.get(id))) {
        return DefectSolutionKind.END;
      }
      return action == null && ListingOption.isRecommended(statesOf(id).listings()) ? DefectSolutionKind.LISTING : null;
    }

    boolean isNoPriceRecommended(Integer id) {
      return actions.get(id) == null && NoPriceOption.isRecommended(statesOf(id).noPrices());
    }
  }

  private Corrections corrections(User user, Map<Securitycurrency<?>, List<InstrumentDefect>> defective) {
    Map<Integer, SecuritycurrencyConnectorProposal> usable = new HashMap<>();
    Map<Integer, ConnectorProposalResult> results = new HashMap<>();
    Map<Integer, SecuritycurrencyConnectorProposal> stored = findProposals(defective.keySet());
    for (Securitycurrency<?> instrument : defective.keySet()) {
      SecuritycurrencyConnectorProposal proposal = stored.get(instrument.getIdSecuritycurrency());
      ConnectorProposalResult result = proposal == null || !isUsable(proposal, instrument) ? null
          : readResult(proposal);
      if (result != null) {
        usable.put(instrument.getIdSecuritycurrency(), proposal);
        results.put(instrument.getIdSecuritycurrency(), result);
      }
    }
    Map<Security, List<InstrumentDefect>> securities = new LinkedHashMap<>();
    defective.forEach((instrument, ofInstrument) -> {
      if (instrument instanceof Security security) {
        securities.put(security, ofInstrument);
      }
    });
    Map<Integer, DefectSolution> actions = solutionService.missingActions(securities.keySet());
    if (!UserAccessHelper.isAdmin(user)) {
      Map<Integer, StateOptions> states = stateOptionService.options(securities, results, actions, Map.of()).entrySet()
          .stream().collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().withoutAdministration()));
      return new Corrections(usable, results, Map.of(), Map.of(), states);
    }
    Map<Integer, List<EndOption>> ends = solutionService.ends(securities.keySet(), results, actions);
    return new Corrections(usable, results, actions, ends,
        stateOptionService.options(securities, results, actions, ends));
  }

  private Map<Integer, SecuritycurrencyConnectorProposal> findProposals(Set<Securitycurrency<?>> instruments) {
    return instruments.isEmpty() ? Map.of()
        : proposals
            .findByIdSecuritycurrencyIn(instruments.stream().map(Securitycurrency::getIdSecuritycurrency).toList())
            .stream()
            .collect(Collectors.toMap(SecuritycurrencyConnectorProposal::getIdSecuritycurrency, Function.identity()));
  }

  private static boolean isUsable(SecuritycurrencyConnectorProposal proposal, Securitycurrency<?> instrument) {
    return proposal.getCheckedAt().isAfter(now().minusDays(VALID_DAYS)) && proposal.isOfPresentListing(instrument);
  }

  private ConnectorProposalResult readResult(SecuritycurrencyConnectorProposal proposal) {
    try {
      return objectMapper.readValue(proposal.getResultJson(), ConnectorProposalResult.class);
    } catch (RuntimeException e) {
      log.warn("The connectors found for instrument {} cannot be read: {}", proposal.getIdSecuritycurrency(),
          e.getMessage());
      return null;
    }
  }

  private static ConnectorProposalRow toRow(Securitycurrency<?> instrument, InstrumentDefect defect, Corrections found,
      boolean changeRequest) {
    Integer id = instrument.getIdSecuritycurrency();
    DefectField field = DefectField.fromColumn(defect.field).orElseThrow();
    ConnectorProposalResult result = found.results().get(id);
    boolean searched = result != null && result.of(field) != null;
    List<ConnectorOption> options = options(instrument, defect, found);
    DefectSolutionKind preferred = found.preferred(id);
    boolean dividend = field == DefectField.ID_CONNECTOR_DIVIDEND;
    if (dividend && preferred == DefectSolutionKind.LISTING) {
      // The distributions are the same on every exchange
      preferred = null;
    }
    Security security = instrument instanceof Security s ? s : null;
    return new ConnectorProposalRow(id, security == null ? "C" : "S", instrument.getName(),
        security == null ? null : security.getIsin(),
        instrument instanceof Currencypair pair ? pair.getToCurrency() : security.getCurrency(),
        security == null ? null : security.getStockexchange().getName(), defect.field, defect.cause,
        defect.lastSuccessDate, searched ? found.proposals().get(id).getCheckedAt() : null, changeRequest,
        preferred == null && isRecommended(options), preferred, options,
        dividend ? found.statesOf(id).frequencies() : List.of());
  }

  /** Adds a row for the corrections of a security as a whole, if there are any. */
  private static <O> void addRow(List<SecurityProposalRow<O>> rows, Security security,
      List<InstrumentDefect> ofSecurity, Corrections found, boolean recommended, List<DefectField> replaced,
      List<O> options) {
    if (options.isEmpty()) {
      return;
    }
    SecuritycurrencyConnectorProposal proposal = found.proposals().get(security.getIdSecuritycurrency());
    boolean local = options.getFirst() instanceof EndOption end && end.local();
    rows.add(new SecurityProposalRow<>(security.getIdSecuritycurrency(), security.getName(), security.getIsin(),
        security.getCurrency(), security.getStockexchange().getName(),
        ofSecurity.stream().filter(defect -> DefectField.ID_CONNECTOR_HISTORY.getColumn().equals(defect.field))
            .map(defect -> defect.lastSuccessDate).filter(Objects::nonNull).findFirst().orElse(null),
        proposal == null || local ? null : proposal.getCheckedAt(), recommended,
        replaced.stream().map(DefectField::getColumn).toList(), options));
  }

  /**
   * The connectors found for a defective field, empty when they were not searched. The present one is the defective one
   * and left out, unless it was only given up after too many failures and has delivered again in the search: saving it
   * then starts its attempts anew.
   */
  private static List<ConnectorOption> options(Securitycurrency<?> instrument, InstrumentDefect defect,
      Corrections found) {
    DefectField field = DefectField.fromColumn(defect.field).orElseThrow();
    ConnectorProposalResult result = found.results().get(instrument.getIdSecuritycurrency());
    List<ConnectorOption> searched = result == null ? null : result.of(field);
    return searched == null ? List.of()
        : searched.stream().filter(option -> !isPresent(instrument, field, option)
            || defect.cause == DefectCause.RETRY_EXHAUSTED && option.problem() == null).toList();
  }

  private static boolean isRecommended(List<ConnectorOption> options) {
    return !options.isEmpty() && (options.getFirst().confirmed() || replacesOtherCurrency(options.getFirst()));
  }

  /**
   * Stored prices in another currency are what has to be replaced, unless the currency of the security is the wrong
   * one. Another instance that loads the same ISIN, currency and exchange from this address rules that out.
   */
  private static boolean replacesOtherCurrency(ConnectorOption option) {
    return option.storedCurrency() != null && !option.sourceDomains().isEmpty();
  }

  private static boolean isPresent(Securitycurrency<?> instrument, DefectField field, ConnectorOption option) {
    return option.idConnector().equals(field.getValue(instrument)) && Objects
        .equals(DefectField.trimToNull(option.urlExtension()), DefectField.trimToNull(field.getUrlExtend(instrument)));
  }

  // ---- start

  /** Enqueues a search. Nothing is enqueued while one is waiting or running. */
  public void start() {
    if (!isPending()) {
      tasks.save(new TaskDataChange(TASK_TYPE, TaskDataExecPriority.PRIO_NORMAL));
    }
  }

  private boolean isPending() {
    return List.of(ProgressStateType.PROG_WAITING, ProgressStateType.PROG_RUNNING).stream()
        .anyMatch(state -> tasks.existsByIdTaskAndProgressStateType(TASK_TYPE.getValue(), state.getValue()));
  }

  private static LocalDateTime now() {
    return LocalDateTime.now(ZoneOffset.UTC).withNano(0);
  }
}
