package grafioschtrader.calendar;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeSet;

import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.ClientClock;
import grafioschtrader.calendar.RuleSetCheck.AffectedExchange;
import grafioschtrader.calendar.RuleSetCheck.Finding;
import grafioschtrader.calendar.RuleSetCheck.FindingCode;
import grafioschtrader.calendar.RuleSetCheck.RuleSetChange;
import grafioschtrader.calendar.rule.HolidayRuleSet;
import grafioschtrader.calendar.rule.RuleSetHierarchy;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.TradingCalendarRuleSet;
import grafioschtrader.repository.RuleSetViolation;
import grafioschtrader.repository.StockexchangeJpaRepository;
import grafioschtrader.repository.StockexchangeMicJpaRepository;
import grafioschtrader.repository.TradingCalendarRuleSetJpaRepository;
import grafioschtrader.repository.TradingDaysMinusJpaRepository;
import grafioschtrader.repository.TradingDaysPlusJpaRepository;
import grafioschtrader.service.TradingCalendarRuleYamlValidator;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks a rule set before it is saved: whether it is valid, whether its closures agree with the ones the exchange
 * published, and which stored calendars it would change. It stores nothing and calls no address.
 */
@Service
public class TradingCalendarRuleSetCheckService {

  private static final JsonMapper HASH_MAPPER = JsonMapper.shared();

  private final TradingCalendarRuleSetJpaRepository ruleSets;
  private final TradingCalendarRuleYamlValidator yamlValidator;
  private final TradingDaysPlusJpaRepository tradingDaysPlus;
  private final TradingDaysMinusJpaRepository tradingDaysMinus;
  private final StockexchangeJpaRepository stockexchanges;
  private final StockexchangeMicJpaRepository stockexchangeMics;
  private final MessageSource messageSource;

  public TradingCalendarRuleSetCheckService(TradingCalendarRuleSetJpaRepository ruleSets,
      TradingCalendarRuleYamlValidator yamlValidator, TradingDaysPlusJpaRepository tradingDaysPlus,
      TradingDaysMinusJpaRepository tradingDaysMinus, StockexchangeJpaRepository stockexchanges,
      StockexchangeMicJpaRepository stockexchangeMics, MessageSource messageSource) {
    this.ruleSets = ruleSets;
    this.yamlValidator = yamlValidator;
    this.tradingDaysPlus = tradingDaysPlus;
    this.tradingDaysMinus = tradingDaysMinus;
    this.stockexchanges = stockexchanges;
    this.stockexchangeMics = stockexchangeMics;
    this.messageSource = messageSource;
  }

  /** Everything a user agrees to. A difference in any part of it makes the check outdated. */
  private record HashedContent(TradingCalendarRuleSetDraft draft, List<PublishedYear> publishedYears, Integer idStored,
      Integer version, List<LocalDate> closures, List<RuleSetChange> changes) {
  }

  /**
   * Checks an unsaved rule set.
   *
   * @param ruleSet        the unsaved state; with the id of the stored rule set it replaces, or null for a new one
   * @param publishedYears valid published years, empty for a diagnosis without evidence
   * @return the result, which ends with the first step that makes the following ones impossible
   */
  @Transactional(readOnly = true)
  public RuleSetCheck check(TradingCalendarRuleSet ruleSet, List<PublishedYear> publishedYears) {
    return check(ruleSet, publishedYears, true);
  }

  /**
   * Compares a stored rule set with published years, the first step of a correction.
   *
   * @param idRuleSet the stored rule set
   * @return the result, never savable because nothing changes
   */
  @Transactional(readOnly = true)
  public RuleSetCheck checkStored(Integer idRuleSet, List<PublishedYear> publishedYears) {
    return check(ruleSets.findById(idRuleSet).orElseThrow(), publishedYears, false);
  }

  private RuleSetCheck check(TradingCalendarRuleSet ruleSet, List<PublishedYear> publishedYears, boolean draft) {
    List<Finding> findings = new ArrayList<>();
    if (!addViolations(ruleSet, findings)) {
      return new RuleSetCheck(false, null, null, null, findings, List.of(), List.of(), List.of());
    }
    Integer id = ruleSet.getId();
    RuleSetHierarchy stored = new RuleSetHierarchy(ruleSets.findAll());
    RuleSetHierarchy changed = draft ? stored.with(ruleSet) : stored;
    SortedSet<LocalDate> tradingDates = new TreeSet<>(tradingDaysPlus.findAllTradingDates());

    RuleSetEvaluation evaluation = new RuleSetEvaluation(id, changed, tradingDates);
    evaluation.compare(publishedYears);
    evaluation.addRuleWarnings();
    evaluation.addSourceWarnings(publishedYears);
    evaluation.addYearWarnings();
    if (ruleSet.getMic() != null && !stockexchangeMics.existsById(ruleSet.getMic())) {
      evaluation.findings.add(new Finding(FindingCode.MIC_UNKNOWN,
          "GT does not know the MIC %s. Check it for a typing error.".formatted(ruleSet.getMic())));
    }
    if (draft && (id == null || !Objects.equals(stored.get(id).getIdExtendsRuleSet(), ruleSet.getIdExtendsRuleSet()))) {
      evaluation.addParentCorrections();
    }
    List<RuleSetChange> changes = draft && id != null ? changes(id, stored, changed, tradingDates, evaluation.period())
        : List.of();
    changes.stream().filter(change -> change.idTradingCalendarRuleSet().equals(id)).findFirst()
        .ifPresent(evaluation::addUnprovenChange);

    findings.addAll(evaluation.findings);
    boolean savable = draft && !evaluation.comparedYears.isEmpty()
        && findings.stream().noneMatch(finding -> finding.severity() == RuleSetCheck.Severity.ERROR);
    String checkHash = savable ? hash(new HashedContent(TradingCalendarRuleSetDraft.of(ruleSet), sorted(publishedYears),
        id, id == null ? null : stored.get(id).getVersion(), List.copyOf(evaluation.tradingClosures().keySet()),
        changes)) : null;
    return new RuleSetCheck(savable, checkHash, evaluation.period().coveredFrom(evaluation.effective()),
        evaluation.period().coveredThrough(evaluation.effective()), findings, evaluation.comparisons, changes,
        evaluation.closures(ClientClock.today().getYear()));
  }

  /** @return whether the rule set can be resolved, so that the check can go on */
  private boolean addViolations(TradingCalendarRuleSet ruleSet, List<Finding> findings) {
    List<String> yamlErrors = yamlValidator.validate(ruleSet.getRuleYaml());
    if (!yamlErrors.isEmpty()) {
      yamlErrors.forEach(error -> findings.add(new Finding(FindingCode.YAML_INVALID, error)));
      return false;
    }
    boolean resolvable = true;
    for (RuleSetViolation violation : ruleSets.findViolations(ruleSet, ruleSet.getId())) {
      String message = messageSource.getMessage(violation.messageKey(), violation.messageArgs(), Locale.ENGLISH);
      findings.add(new Finding(FindingCode.valueOf(violation.type().name()),
          violation.idOther() == null ? message : message + " (idTradingCalendarRuleSet " + violation.idOther() + ")"));
      resolvable &= switch (violation.type()) {
      case MIC_USED, NAME_USED, RULE_SET_EMPTY -> true;
      case YAML_INVALID, PARENT_UNKNOWN, INHERITANCE_CYCLE, RANGE_EMPTY -> false;
      };
    }
    return resolvable;
  }

  /**
   * The effect on the changed rule set and on every set below it. A child can change although the closures of its
   * parent stay the same, because it inherits only the rules.
   */
  private List<RuleSetChange> changes(Integer id, RuleSetHierarchy stored, RuleSetHierarchy changed,
      SortedSet<LocalDate> tradingDates, CalendarPeriod period) {
    List<RuleSetChange> changes = new ArrayList<>();
    for (Integer idAffected : changed.withDescendants(id)) {
      HolidayRuleSet before = resolveStored(stored, idAffected);
      HolidayRuleSet after = changed.resolve(idAffected);
      SortedSet<LocalDate> added = closureDates(after, tradingDates);
      SortedSet<LocalDate> removed = closureDates(before, tradingDates);
      SortedSet<LocalDate> previous = new TreeSet<>(removed);
      removed.removeAll(added);
      added.removeAll(previous);
      var change = new RuleSetChange(idAffected, changed.get(idAffected).getName(), changed.get(idAffected).getMic(),
          period.coveredFrom(before), period.coveredThrough(before), period.coveredFrom(after),
          period.coveredThrough(after), List.copyOf(added), List.copyOf(removed), exchanges(idAffected, removed));
      if (!added.isEmpty() || !removed.isEmpty()
          || !Objects.equals(change.coveredFromBefore(), change.coveredFromAfter())
          || !Objects.equals(change.coveredThroughBefore(), change.coveredThroughAfter())) {
        changes.add(change);
      }
    }
    return changes;
  }

  /**
   * Rules that were saved before a stricter validation give no closures, and a draft has to be able to correct them.
   */
  private static HolidayRuleSet resolveStored(RuleSetHierarchy stored, Integer id) {
    try {
      return stored.resolve(id);
    } catch (IllegalStateException e) {
      return new HolidayRuleSet();
    }
  }

  private static SortedSet<LocalDate> closureDates(HolidayRuleSet ruleSet, SortedSet<LocalDate> tradingDates) {
    return new TreeSet<>(RuleSetEvaluation.tradingClosures(ruleSet, tradingDates).keySet());
  }

  private List<AffectedExchange> exchanges(Integer idRuleSet, SortedSet<LocalDate> removed) {
    return stockexchanges.findByIdTradingCalendarRuleSetIn(List.of(idRuleSet)).stream()
        .sorted(Comparator.comparing(Stockexchange::getIdStockexchange)).map(exchange -> {
          SortedSet<LocalDate> stillClosed = new TreeSet<>();
          if (!removed.isEmpty()) {
            stillClosed.addAll(
                tradingDaysMinus.findUserDatesInRange(exchange.getIdStockexchange(), removed.first(), removed.last()));
            stillClosed.retainAll(removed);
          }
          return new AffectedExchange(exchange.getIdStockexchange(), exchange.getName(), exchange.getMic(),
              List.copyOf(stillClosed));
        }).toList();
  }

  private static List<PublishedYear> sorted(List<PublishedYear> publishedYears) {
    return publishedYears.stream().sorted(Comparator.comparing(PublishedYear::year))
        .map(year -> new PublishedYear(year.year(), year.sourceUrl(), year.closures().stream().sorted().toList()))
        .toList();
  }

  private static String hash(HashedContent content) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(HASH_MAPPER.writeValueAsString(content).getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
