package grafioschtrader.repository;

import java.lang.annotation.Annotation;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.apache.commons.lang3.SerializationUtils;
import org.springframework.beans.factory.annotation.Autowired;

import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.BaseRepositoryImpl;
import grafiosch.repository.RepositoryHelper;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.calendar.rule.HolidayRuleSet;
import grafioschtrader.calendar.rule.HolidayRuleSetYamlParser;
import grafioschtrader.calendar.rule.RuleSetHierarchy;
import grafioschtrader.entities.TradingCalendarRuleSet;
import grafioschtrader.repository.RuleSetViolation.Type;
import grafioschtrader.repository.TradingCalendarRuleSetJpaRepository.IdRuleSetUsage;
import grafioschtrader.service.TradingCalendarRuleYamlValidator;
import grafioschtrader.types.TaskTypeExtended;

public class TradingCalendarRuleSetJpaRepositoryImpl extends BaseRepositoryImpl<TradingCalendarRuleSet>
    implements TradingCalendarRuleSetJpaRepositoryCustom {

  @Autowired
  private TradingCalendarRuleSetJpaRepository tradingCalendarRuleSetJpaRepository;

  @Autowired
  private TradingCalendarRuleYamlValidator tradingCalendarRuleYamlValidator;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Override
  public TradingCalendarRuleSet saveOnlyAttributes(TradingCalendarRuleSet ruleSet,
      TradingCalendarRuleSet existingEntity, final Set<Class<? extends Annotation>> updatePropertyLevelClasses)
      throws Exception {
    validateRuleSet(ruleSet, existingEntity == null ? null : existingEntity.getId());
    // Read the previous closure-affecting fields before the save overwrites the existing entity.
    String oldRuleYaml = existingEntity == null ? null : existingEntity.getRuleYaml();
    Integer oldExtends = existingEntity == null ? null : existingEntity.getIdExtendsRuleSet();

    TradingCalendarRuleSet saved = RepositoryHelper.saveOnlyAttributes(tradingCalendarRuleSetJpaRepository, ruleSet,
        existingEntity, updatePropertyLevelClasses);

    enqueueCalendarRebuildOnRuleChange(saved, existingEntity != null, oldRuleYaml, oldExtends);
    return saved;
  }

  /**
   * Schedules a trading calendar rebuild when a rule change alters the closures the set produces. Only an update to an
   * existing set matters: a newly created set has no exchange using it yet. The single job rebuilds every exchange that
   * uses this set or a set that extends it, so one change never fans out into many jobs.
   */
  private void enqueueCalendarRebuildOnRuleChange(TradingCalendarRuleSet saved, boolean isUpdate, String oldRuleYaml,
      Integer oldExtends) {
    if (!isUpdate) {
      return;
    }
    boolean closureAffectingChange = !Objects.equals(oldRuleYaml, saved.getRuleYaml())
        || !Objects.equals(oldExtends, saved.getIdExtendsRuleSet());
    if (!closureAffectingChange) {
      return;
    }
    Integer idRuleSet = saved.getIdTradingCalendarRuleSet();
    String entityName = TradingCalendarRuleSet.class.getSimpleName();
    // The id of this task type may also be one of a stock exchange
    if (!taskDataChangeJpaRepository.existsByIdTaskAndEntityAndIdEntityAndProgressStateType(
        TaskTypeExtended.CREATE_STOCK_EXCHANGE_CALENDAR_BY_RULE_SET.getValue(), entityName, idRuleSet,
        ProgressStateType.PROG_WAITING.getValue())) {
      taskDataChangeJpaRepository.save(new TaskDataChange(TaskTypeExtended.CREATE_STOCK_EXCHANGE_CALENDAR_BY_RULE_SET,
          TaskDataExecPriority.PRIO_LOW, LocalDateTime.now(), idRuleSet, entityName));
    }
  }

  /**
   * Rejects a rule set that cannot produce a usable calendar. This runs on every persisting path, not only on the REST
   * update, because a broken rule set would otherwise surface much later as a silently wrong trading calendar.
   */
  private void validateRuleSet(TradingCalendarRuleSet ruleSet, Integer idStored) {
    List<RuleSetViolation> violations = findViolations(ruleSet, idStored);
    if (!violations.isEmpty()) {
      throw violations.getFirst().toException();
    }
  }

  @Override
  public List<RuleSetViolation> findViolations(TradingCalendarRuleSet ruleSet, Integer idStored) {
    List<String> yamlErrors = tradingCalendarRuleYamlValidator.validate(ruleSet.getRuleYaml());
    if (!yamlErrors.isEmpty()) {
      return List.of(new RuleSetViolation(Type.YAML_INVALID, "rule.yaml", "gt.calendar.rule.yaml.invalid", null,
          String.join("; ", yamlErrors)));
    }
    List<RuleSetViolation> violations = new ArrayList<>();
    if (ruleSet.getIdExtendsRuleSet() == null && HolidayRuleSetYamlParser.parse(ruleSet.getRuleYaml()).isEmpty()) {
      violations.add(new RuleSetViolation(Type.RULE_SET_EMPTY, "rule.yaml", "gt.calendar.rule.empty", null));
    }
    addHierarchyViolations(ruleSet, idStored, violations);
    addDuplicateViolations(ruleSet, idStored, violations);
    return violations;
  }

  /**
   * An inheritance cycle would make every calendar calculation of the involved sets recurse until the stack overflows.
   * An empty range gives a set without any closure, because a child can narrow the range of its parent but never extend
   * it. That also concerns the sets below the changed one.
   */
  private void addHierarchyViolations(TradingCalendarRuleSet ruleSet, Integer idStored,
      List<RuleSetViolation> violations) {
    RuleSetHierarchy stored = new RuleSetHierarchy(tradingCalendarRuleSetJpaRepository.findAll());
    RuleSetHierarchy changed = stored.with(ruleSet);
    if (changed.isCyclic(idStored)) {
      violations
          .add(new RuleSetViolation(Type.INHERITANCE_CYCLE, "id.extends.rule.set", "gt.calendar.rule.cycle", null));
      return;
    }
    if (changed.isParentMissing(idStored)) {
      violations.add(
          new RuleSetViolation(Type.PARENT_UNKNOWN, "id.extends.rule.set", "gt.calendar.rule.parent.unknown", null));
      return;
    }
    for (Integer id : changed.withDescendants(idStored)) {
      boolean own = Objects.equals(id, idStored);
      if (changed.resolve(id).isRangeEmpty() && (own || !stored.resolve(id).isRangeEmpty())) {
        violations.add(new RuleSetViolation(Type.RANGE_EMPTY, "rule.yaml", "gt.calendar.rule.range.empty",
            own ? null : id, changed.get(id).getName()));
      }
    }
  }

  private void addDuplicateViolations(TradingCalendarRuleSet ruleSet, Integer idStored,
      List<RuleSetViolation> violations) {
    if (ruleSet.getMic() != null) {
      tradingCalendarRuleSetJpaRepository.findByMic(ruleSet.getMic()).filter(other -> !other.getId().equals(idStored))
          .ifPresent(other -> violations.add(new RuleSetViolation(Type.MIC_USED, "mic",
              "gt.calendar.rule.mic.duplicate", other.getId(), ruleSet.getMic(), other.getName())));
    }
    tradingCalendarRuleSetJpaRepository.findByName(ruleSet.getName()).filter(other -> !other.getId().equals(idStored))
        .ifPresent(other -> violations.add(new RuleSetViolation(Type.NAME_USED, "name",
            "gt.calendar.rule.name.duplicate", other.getId(), ruleSet.getName())));
  }

  @Override
  public void assertDeletable(Integer idTradingCalendarRuleSet) {
    int usedBy = tradingCalendarRuleSetJpaRepository.countUsingStockexchanges(idTradingCalendarRuleSet);
    if (usedBy > 0) {
      throw new DataViolationException("name", "gt.calendar.rule.inuse", new Object[] { usedBy });
    }
    List<TradingCalendarRuleSet> children = tradingCalendarRuleSetJpaRepository.findAll().stream()
        .filter(rs -> idTradingCalendarRuleSet.equals(rs.getIdExtendsRuleSet())).toList();
    if (!children.isEmpty()) {
      throw new DataViolationException("name", "gt.calendar.rule.extended.by",
          new Object[] { children.stream().map(TradingCalendarRuleSet::getName).collect(Collectors.joining(", ")) });
    }
  }

  @Override
  public List<TradingCalendarRuleSet> getAllRuleSets() {
    List<TradingCalendarRuleSet> ruleSets = tradingCalendarRuleSetJpaRepository.findAllByOrderByNameAsc();
    Map<Integer, String> nameById = ruleSets.stream().collect(
        Collectors.toMap(TradingCalendarRuleSet::getIdTradingCalendarRuleSet, TradingCalendarRuleSet::getName));
    Map<Integer, Integer> usage = tradingCalendarRuleSetJpaRepository.countUsingStockexchangesGrouped().stream()
        .collect(Collectors.toMap(IdRuleSetUsage::getIdTradingCalendarRuleSet, IdRuleSetUsage::getUsedByExchanges));
    ruleSets.forEach(rs -> {
      rs.setNameExtendsRuleSet(rs.getIdExtendsRuleSet() == null ? null : nameById.get(rs.getIdExtendsRuleSet()));
      rs.setUsedByExchanges(usage.getOrDefault(rs.getIdTradingCalendarRuleSet(), 0));
    });
    return ruleSets;
  }

  @Override
  public List<ValueKeyHtmlSelectOptions> getRuleSetOptions() {
    return tradingCalendarRuleSetJpaRepository.findAllByOrderByNameAsc().stream()
        .map(rs -> new ValueKeyHtmlSelectOptions(rs.getIdTradingCalendarRuleSet().toString(),
            rs.getMic() == null ? rs.getName() : rs.getName() + " (" + rs.getMic() + ")"))
        .toList();
  }

  @Override
  public Map<String, Integer> getRuleSetIdByMic() {
    return tradingCalendarRuleSetJpaRepository.findAll().stream().filter(rs -> rs.getMic() != null)
        .collect(Collectors.toMap(TradingCalendarRuleSet::getMic, TradingCalendarRuleSet::getIdTradingCalendarRuleSet));
  }

  @Override
  public HolidayRuleSet getResolvedRuleSet(Integer idTradingCalendarRuleSet) {
    return loadWithAncestors(idTradingCalendarRuleSet).resolve(idTradingCalendarRuleSet);
  }

  @Override
  public Set<Integer> getRuleSetWithDescendants(Integer idTradingCalendarRuleSet) {
    return new RuleSetHierarchy(tradingCalendarRuleSetJpaRepository.findAll())
        .withDescendants(idTradingCalendarRuleSet);
  }

  /** Loads one rule set and the chain of sets it extends, all that is needed to resolve it. */
  private RuleSetHierarchy loadWithAncestors(Integer idTradingCalendarRuleSet) {
    Map<Integer, TradingCalendarRuleSet> chain = new HashMap<>();
    Integer current = idTradingCalendarRuleSet;
    while (current != null && !chain.containsKey(current)) {
      TradingCalendarRuleSet ruleSet = tradingCalendarRuleSetJpaRepository.findById(current).orElse(null);
      if (ruleSet == null) {
        break;
      }
      chain.put(current, ruleSet);
      current = ruleSet.getIdExtendsRuleSet();
    }
    return new RuleSetHierarchy(chain.values());
  }

  @Override
  public SortedMap<String, String> previewClosures(Integer idTradingCalendarRuleSet, String ruleYaml, int year) {
    RuleSetHierarchy hierarchy = loadWithAncestors(idTradingCalendarRuleSet);
    if (ruleYaml != null && hierarchy.get(idTradingCalendarRuleSet) != null) {
      TradingCalendarRuleSet unsaved = SerializationUtils.clone(hierarchy.get(idTradingCalendarRuleSet));
      unsaved.setRuleYaml(ruleYaml);
      hierarchy = hierarchy.with(unsaved);
    }
    SortedMap<String, String> closures = new TreeMap<>();
    hierarchy.resolve(idTradingCalendarRuleSet).closuresWithRuleName(year)
        .forEach((date, ruleName) -> closures.put(date.toString(), ruleName));
    return closures;
  }

  @Override
  public List<String> validateRuleYaml(String ruleYaml) {
    return tradingCalendarRuleYamlValidator.validate(ruleYaml);
  }
}
