package grafioschtrader.mcp;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.BaseConstants;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafioschtrader.calendar.CalendarPeriod;
import grafioschtrader.calendar.PublishedYear;
import grafioschtrader.calendar.RuleSetCheck;
import grafioschtrader.calendar.TradingCalendarRuleSetCheckService;
import grafioschtrader.calendar.TradingCalendarRuleSetDraft;
import grafioschtrader.calendar.TradingCalendarRuleSetDraft.MicFixedException;
import grafioschtrader.calendar.TradingCalendarRuleSetSaveService;
import grafioschtrader.calendar.TradingCalendarRuleSetSaveService.NotSavableException;
import grafioschtrader.calendar.TradingCalendarRuleSetSaveService.Outcome;
import grafioschtrader.calendar.TradingCalendarRuleSetSaveService.SaveResult;
import grafioschtrader.calendar.rule.HolidayRuleSet;
import grafioschtrader.calendar.rule.RuleSetHierarchy;
import grafioschtrader.connector.instrument.generic.ConnectorDraftException;
import grafioschtrader.connector.instrument.generic.ConnectorDraftReader;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.StockexchangeMic;
import grafioschtrader.entities.TradingCalendarRuleSet;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.StockexchangeJpaRepository;
import grafioschtrader.repository.StockexchangeMicJpaRepository;
import grafioschtrader.repository.TradingCalendarRuleSetJpaRepository;
import grafioschtrader.repository.TradingCalendarRuleSetJpaRepository.IdRuleSetUsage;
import grafioschtrader.repository.TradingDaysPlusJpaRepository;

/** Does the work of {@link GTMcpCalendarRuleTools} and checks what a client sends. */
@Service
@ConditionalOnProperty(prefix = "gt.use", name = "mcp", havingValue = "true")
public class McpCalendarRuleToolService {

  private static final Logger log = LoggerFactory.getLogger(McpCalendarRuleToolService.class);

  static final String GUIDE = "tradingcalendar/guide-rules.md";
  static final String ID_PARAMETER = "idTradingCalendarRuleSet";

  private final TradingCalendarRuleSetJpaRepository ruleSets;
  private final StockexchangeJpaRepository stockexchanges;
  private final StockexchangeMicJpaRepository stockexchangeMics;
  private final SecurityJpaRepository securities;
  private final TradingDaysPlusJpaRepository tradingDaysPlus;
  private final TradingCalendarRuleSetCheckService checkService;
  private final TradingCalendarRuleSetSaveService saveService;

  public McpCalendarRuleToolService(TradingCalendarRuleSetJpaRepository ruleSets,
      StockexchangeJpaRepository stockexchanges, StockexchangeMicJpaRepository stockexchangeMics,
      SecurityJpaRepository securities, TradingDaysPlusJpaRepository tradingDaysPlus,
      TradingCalendarRuleSetCheckService checkService, TradingCalendarRuleSetSaveService saveService) {
    this.ruleSets = ruleSets;
    this.stockexchanges = stockexchanges;
    this.stockexchangeMics = stockexchangeMics;
    this.securities = securities;
    this.tradingDaysPlus = tradingDaysPlus;
    this.checkService = checkService;
    this.saveService = saveService;
  }

  /**
   * A rule set without its rules. Range and closures are those after merging with the sets it extends.
   *
   * @param usedByExchanges    number of stock exchanges that calculate their calendar with it
   * @param savesDirectly      whether a change by the current user takes effect without a change request
   * @param enumeratedClosures number of closures listed by date, for the current and each later covered year
   */
  public record RuleSetInfo(Integer idTradingCalendarRuleSet, String mic, String name, Integer idExtendsRuleSet,
      int usedByExchanges, boolean savesDirectly, Integer coveredFrom, Integer coveredThrough,
      SortedMap<Integer, Integer> enumeratedClosures) {
  }

  /** What GT knows about a MIC, as a start for the research. */
  public record KnownMic(String mic, String name, String countryCode, String city, String website) {
  }

  /** Where the calendar of a stock exchange comes from. */
  public enum CalendarSource {
    RULE_SET, INDEX, NONE
  }

  /** @param idSource id of the rule set or index, null without a source */
  public record ExchangeInfo(Integer idStockexchange, String name, CalendarSource calendarSource, Integer idSource,
      String nameSource) {
  }

  /**
   * @param calendarFrom    first day of the global trading calendar
   * @param calendarThrough its last day
   * @param knownMic        only when asked for a MIC that GT knows
   * @param stockexchange   only when asked for a MIC that a stock exchange in GT has
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record RuleSetList(LocalDate calendarFrom, LocalDate calendarThrough, List<RuleSetInfo> ruleSets,
      KnownMic knownMic, ExchangeInfo stockexchange) implements McpToolExecutor.RowCount {
    @Override
    public int rowCount() {
      return ruleSets.size();
    }
  }

  /** A set that is extended, with the rules it passes on. */
  public record Parent(Integer idTradingCalendarRuleSet, String name, String mic, String ruleYaml) {
  }

  /** @param parents the sets this one extends, root first */
  public record StoredRuleSet(Integer idTradingCalendarRuleSet, TradingCalendarRuleSetDraft draft,
      List<Parent> parents) {
  }

  /** The guide on how to write rules. */
  public record Guide(String guide) {
  }

  /** What became of a rule set. */
  public record SavedRuleSet(Outcome outcome, Integer idTradingCalendarRuleSet, List<String> nextSteps) {
  }

  /** Gives the published years a name, so that an error names their position. */
  private record PublishedYears(List<PublishedYear> publishedYears) {
  }

  RuleSetList listRuleSets(String mic) {
    User user = currentUser();
    String wantedMic = mic == null || mic.isBlank() ? null : mic.trim().toUpperCase(Locale.ROOT);
    var period = new CalendarPeriod(tradingDaysPlus.findTopByOrderByTradingDateAsc().getTradingDate(),
        tradingDaysPlus.findTopByOrderByTradingDateDesc().getTradingDate());
    List<TradingCalendarRuleSet> all = ruleSets.findAllByOrderByNameAsc();
    var hierarchy = new RuleSetHierarchy(all);
    Map<Integer, Integer> usage = new HashMap<>();
    for (IdRuleSetUsage used : ruleSets.countUsingStockexchangesGrouped()) {
      usage.put(used.getIdTradingCalendarRuleSet(), used.getUsedByExchanges());
    }
    List<RuleSetInfo> infos = all.stream().filter(ruleSet -> wantedMic == null || wantedMic.equals(ruleSet.getMic()))
        .map(ruleSet -> info(ruleSet, hierarchy, usage.getOrDefault(ruleSet.getId(), 0), period, user)).toList();
    KnownMic knownMic = wantedMic == null ? null
        : stockexchangeMics.findById(wantedMic).map(McpCalendarRuleToolService::knownMic).orElse(null);
    ExchangeInfo exchange = wantedMic == null ? null
        : stockexchanges.findByMic(wantedMic).map(this::exchangeInfo).orElse(null);
    return new RuleSetList(period.from(), period.through(), infos, knownMic, exchange);
  }

  private static RuleSetInfo info(TradingCalendarRuleSet ruleSet, RuleSetHierarchy hierarchy, int usedByExchanges,
      CalendarPeriod period, User user) {
    Integer from = null;
    Integer through = null;
    SortedMap<Integer, Integer> enumerated = new TreeMap<>();
    try {
      HolidayRuleSet effective = hierarchy.resolve(ruleSet.getId());
      from = period.coveredFrom(effective);
      through = period.coveredThrough(effective);
      for (int year = LocalDate.now().getYear(); through != null && year <= through; year++) {
        enumerated.put(year, CalendarPeriod.countEnumeratedClosures(effective, year));
      }
    } catch (IllegalStateException e) {
      // One rule set that was saved before a stricter validation must not hide all others
      log.warn("Trading calendar rule set {} cannot be calculated: {}", ruleSet.getId(), e.getMessage());
    }
    return new RuleSetInfo(ruleSet.getId(), ruleSet.getMic(), ruleSet.getName(), ruleSet.getIdExtendsRuleSet(),
        usedByExchanges, UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, ruleSet), from, through,
        enumerated);
  }

  private static KnownMic knownMic(StockexchangeMic mic) {
    return new KnownMic(mic.getMic(), mic.getName(), mic.getCountryCode(), mic.getCity(), mic.getWebsite());
  }

  private ExchangeInfo exchangeInfo(Stockexchange exchange) {
    Integer idRuleSet = exchange.getIdTradingCalendarRuleSet();
    Integer idIndex = exchange.getIdIndexUpdCalendar();
    if (idRuleSet != null) {
      return new ExchangeInfo(exchange.getIdStockexchange(), exchange.getName(), CalendarSource.RULE_SET, idRuleSet,
          ruleSets.findById(idRuleSet).map(TradingCalendarRuleSet::getName).orElse(null));
    }
    return new ExchangeInfo(exchange.getIdStockexchange(), exchange.getName(),
        idIndex == null ? CalendarSource.NONE : CalendarSource.INDEX, idIndex,
        idIndex == null ? null : securities.findById(idIndex).map(Security::getName).orElse(null));
  }

  StoredRuleSet getRuleSet(Integer idRuleSet) {
    requireRuleSet(idRuleSet);
    var hierarchy = new RuleSetHierarchy(ruleSets.findAll());
    return new StoredRuleSet(idRuleSet, TradingCalendarRuleSetDraft.of(hierarchy.get(idRuleSet)),
        hierarchy.ancestors(idRuleSet).stream()
            .map(parent -> new Parent(parent.getId(), parent.getName(), parent.getMic(), parent.getRuleYaml()))
            .toList());
  }

  Guide getGuide() throws IOException {
    return new Guide(new ClassPathResource(GUIDE).getContentAsString(StandardCharsets.UTF_8));
  }

  /**
   * Checks a draft or a stored rule set.
   *
   * @param draft          the draft as the client sent it, null for the stored rule set as it is
   * @param idRuleSet      the stored rule set, which the draft replaces; null for a new one
   * @param publishedYears the published years as the client sent them, null for none
   */
  RuleSetCheck checkRuleSet(Map<String, Object> draft, Integer idRuleSet, List<Map<String, Object>> publishedYears) {
    if (draft == null && idRuleSet == null) {
      throw McpToolException.invalidArgument("draft", "draft or " + ID_PARAMETER);
    }
    if (idRuleSet != null) {
      requireRuleSet(idRuleSet);
    }
    List<PublishedYear> years = readPublishedYears(publishedYears);
    if (draft == null) {
      return checkService.checkStored(idRuleSet, years);
    }
    TradingCalendarRuleSet stored = idRuleSet == null ? null : ruleSets.findById(idRuleSet).orElseThrow();
    try {
      return checkService.check(readDraft(draft).toRuleSet(stored), years);
    } catch (MicFixedException e) {
      throw micFixed(e);
    }
  }

  SavedRuleSet createRuleSet(Map<String, Object> draft, List<Map<String, Object>> publishedYears, String checkHash)
      throws Exception {
    User user = McpConnectorToolService.requireWritable();
    TradingCalendarRuleSetDraft read = readDraft(draft);
    requireCheckHash(checkHash);
    return save(() -> saveService.create(read, readPublishedYears(publishedYears), checkHash, user));
  }

  SavedRuleSet updateRuleSet(Integer idRuleSet, Map<String, Object> draft, List<Map<String, Object>> publishedYears,
      String checkHash, String reason) throws Exception {
    User user = McpConnectorToolService.requireWritable();
    requireRuleSet(idRuleSet);
    TradingCalendarRuleSetDraft read = readDraft(draft);
    requireCheckHash(checkHash);
    if (reason == null || reason.isBlank() || reason.length() > BaseConstants.FID_MAX_LETTERS) {
      throw McpToolException.invalidArgument("reason", "1 - " + BaseConstants.FID_MAX_LETTERS + " characters");
    }
    return save(() -> saveService.update(idRuleSet, read, readPublishedYears(publishedYears), checkHash, reason, user));
  }

  @FunctionalInterface
  private interface Saving {
    SaveResult run() throws Exception;
  }

  private SavedRuleSet save(Saving saving) throws Exception {
    try {
      SaveResult result = saving.run();
      return new SavedRuleSet(result.outcome(), result.ruleSet().getId(), List.of(nextStep(result)));
    } catch (NotSavableException e) {
      throw new McpToolException(McpErrorCode.INVALID_ARGUMENT, "gt.calendar.rule.draft.errors")
          .with("parameter", "draft").with("findings", e.getFindings());
    } catch (MicFixedException e) {
      throw micFixed(e);
    }
  }

  private String nextStep(SaveResult result) {
    return switch (result.outcome()) {
    case CREATED -> nextStepOfNew(result.ruleSet().getMic());
    case UPDATED -> result.calendarsRebuilt() ? """
        The calendars of the affected stock exchanges are rebuilt in the background. Closing days a user entered by \
        hand are kept. A calculated closing day that was deleted by hand returns; openDates is the place for it."""
        : "Name or MIC were changed. No calendar changes.";
    case PROPOSED_CHANGE -> """
        Only a data change request was saved. It has no effect until the creator of the rule set or an administrator \
        accepts it in GT.""";
    case UNCHANGED_STORED -> "Nothing was saved: the stored rule set already has this content.";
    case UNCHANGED_REQUESTED -> """
        Nothing was saved: the user already has an open data change request with this content. It has no effect \
        before somebody accepts it in GT.""";
    };
  }

  private String nextStepOfNew(String mic) {
    if (mic == null) {
      return "No stock exchange uses the rule set yet. The user selects it by its name at the stock exchange in GT.";
    }
    return stockexchanges.findByMic(mic).map(this::exchangeInfo).map(exchange -> """
        No stock exchange uses the rule set yet. The user selects it in GT at the stock exchange "%s". Its calendar \
        now comes from: %s. The rule set replaces that source.""".formatted(exchange.name(),
        exchange.calendarSource() == CalendarSource.NONE ? "no source"
            : exchange.calendarSource() + " " + exchange.nameSource()))
        .orElse("GT has no stock exchange with this MIC yet. When a user creates one, GT proposes this rule set.");
  }

  private static TradingCalendarRuleSetDraft readDraft(Map<String, Object> values) {
    TradingCalendarRuleSetDraft draft = read(values, TradingCalendarRuleSetDraft.class, "draft");
    if (draft.name() == null || draft.name().length() < 2 || draft.name().length() > 64) {
      throw McpToolException.invalidArgument("name", "2 - 64 characters");
    }
    if (draft.mic() != null && draft.mic().length() != 4) {
      throw McpToolException.invalidArgument("mic", "4 characters");
    }
    if (draft.ruleYaml() != null && draft.ruleYaml().length() > TradingCalendarRuleSetDraft.MAX_LENGTH_RULE_YAML) {
      throw McpToolException.invalidArgument("ruleYaml",
          "at most " + TradingCalendarRuleSetDraft.MAX_LENGTH_RULE_YAML + " characters");
    }
    return draft;
  }

  private static List<PublishedYear> readPublishedYears(List<Map<String, Object>> values) {
    if (values == null) {
      return List.of();
    }
    List<PublishedYear> years = read(Map.of("publishedYears", values), PublishedYears.class, "publishedYears")
        .publishedYears();
    if (years.size() > PublishedYear.MAX_YEARS) {
      throw McpToolException.invalidArgument("publishedYears", "at most " + PublishedYear.MAX_YEARS + " years");
    }
    Set<Integer> seen = new HashSet<>();
    for (int i = 0; i < years.size(); i++) {
      String path = "publishedYears[" + i + "]";
      PublishedYear year = years.get(i);
      if (year == null || year.year() == null || year.year() < 1900 || year.year() > 2100 || !seen.add(year.year())) {
        throw McpToolException.invalidArgument(path + ".year", "1900 - 2100, each year once");
      }
      if (!isWebAddress(year.sourceUrl())) {
        throw McpToolException.invalidArgument(path + ".sourceUrl",
            "http or https, at most " + PublishedYear.MAX_LENGTH_URL + " characters");
      }
      requireClosures(year, path + ".closures");
    }
    return years;
  }

  private static void requireClosures(PublishedYear year, String path) {
    List<LocalDate> closures = year.closures();
    if (closures == null || closures.size() > PublishedYear.MAX_CLOSURES
        || closures.stream().anyMatch(date -> date == null || date.getYear() != year.year())
        || new HashSet<>(closures).size() != closures.size()) {
      throw McpToolException.invalidArgument(path,
          "at most " + PublishedYear.MAX_CLOSURES + " different dates of " + year.year());
    }
  }

  private static boolean isWebAddress(String address) {
    if (address == null || address.length() > PublishedYear.MAX_LENGTH_URL) {
      return false;
    }
    try {
      URI uri = URI.create(address);
      return uri.getHost() != null
          && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()));
    } catch (IllegalArgumentException _) {
      return false;
    }
  }

  private static <T> T read(Map<String, Object> values, Class<T> type, String root) {
    try {
      return ConnectorDraftReader.read(values, type, root);
    } catch (ConnectorDraftException e) {
      throw McpConnectorToolService.toToolException(e);
    }
  }

  private static void requireCheckHash(String checkHash) {
    if (checkHash == null || checkHash.isBlank()) {
      throw McpToolException.invalidArgument("checkHash", "from " + GTMcpCalendarRuleTools.CHECK_TOOL);
    }
  }

  private void requireRuleSet(Integer idRuleSet) {
    // Not loaded, so that saving reads the state after it has the lock
    if (idRuleSet == null || !ruleSets.existsById(idRuleSet)) {
      throw McpToolException.invalidArgument(ID_PARAMETER, GTMcpCalendarRuleTools.LIST_TOOL);
    }
  }

  private static McpToolException micFixed(MicFixedException e) {
    return McpToolException.invalidArgument("mic", e.getMic() + ", the MIC of a stored rule set cannot be changed");
  }

  private static User currentUser() {
    return (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
  }
}
