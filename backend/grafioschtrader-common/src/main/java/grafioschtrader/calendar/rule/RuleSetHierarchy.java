package grafioschtrader.calendar.rule;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import grafioschtrader.entities.TradingCalendarRuleSet;

/**
 * A snapshot of trading calendar rule sets with the sets they extend. An unsaved rule set can take the place of a
 * stored one, so that the effect of a change on this set and on every set below it is known before anything is saved.
 */
public class RuleSetHierarchy {

  private final Map<Integer, TradingCalendarRuleSet> byId = new HashMap<>();
  private final Map<Integer, HolidayRuleSet> resolved = new HashMap<>();

  /** @param ruleSets the rule sets including everything they extend; an unsaved one has the id null */
  public RuleSetHierarchy(Collection<TradingCalendarRuleSet> ruleSets) {
    ruleSets.forEach(ruleSet -> byId.put(ruleSet.getId(), ruleSet));
  }

  /**
   * Returns a snapshot in which a rule set replaces the one with the same id.
   *
   * @param ruleSet the unsaved state, with the id null for a new rule set
   * @return a new snapshot, this one stays as it is
   */
  public RuleSetHierarchy with(TradingCalendarRuleSet ruleSet) {
    RuleSetHierarchy changed = new RuleSetHierarchy(byId.values());
    changed.byId.put(ruleSet.getId(), ruleSet);
    return changed;
  }

  public TradingCalendarRuleSet get(Integer id) {
    return byId.get(id);
  }

  /**
   * Resolves a rule set against the chain of sets it extends.
   *
   * @param id the rule set
   * @return its effective form, ready to produce closures
   * @throws IllegalArgumentException when the set or one it extends is missing
   * @throws IllegalStateException    when the YAML of one of them is malformed
   */
  public HolidayRuleSet resolve(Integer id) {
    HolidayRuleSet already = resolved.get(id);
    if (already != null) {
      return already;
    }
    TradingCalendarRuleSet ruleSet = byId.get(id);
    if (ruleSet == null) {
      throw new IllegalArgumentException("Trading calendar rule set not found: " + id);
    }
    HolidayRuleSet own = HolidayRuleSetYamlParser.parse(ruleSet.getRuleYaml());
    // A cycle cannot normally exist because saving rejects it, but a marker guards against a chain corrupted
    // outside the application, which would otherwise recurse until the stack overflows.
    resolved.put(id, own);
    HolidayRuleSet effective = ruleSet.getIdExtendsRuleSet() == null ? own
        : HolidayRuleSetResolver.merge(resolve(ruleSet.getIdExtendsRuleSet()), own);
    resolved.put(id, effective);
    return effective;
  }

  /**
   * The sets a rule set extends directly and through others.
   *
   * @param id the rule set
   * @return the chain from the root to the immediate parent, without missing sets and each set once
   */
  public List<TradingCalendarRuleSet> ancestors(Integer id) {
    List<TradingCalendarRuleSet> chain = new ArrayList<>();
    Set<Integer> visited = new HashSet<>();
    TradingCalendarRuleSet current = byId.get(id);
    while (current != null && visited.add(current.getId())) {
      current = current.getIdExtendsRuleSet() == null ? null : byId.get(current.getIdExtendsRuleSet());
      if (current != null && !visited.contains(current.getId())) {
        chain.addFirst(current);
      }
    }
    return chain;
  }

  /** Whether a set of the chain above the given one is missing. */
  public boolean isParentMissing(Integer id) {
    Set<Integer> visited = new HashSet<>();
    Integer current = id;
    while (visited.add(current)) {
      TradingCalendarRuleSet ruleSet = byId.get(current);
      if (ruleSet == null) {
        return true;
      }
      if (ruleSet.getIdExtendsRuleSet() == null) {
        return false;
      }
      current = ruleSet.getIdExtendsRuleSet();
    }
    return false;
  }

  /** Whether following the extended sets from the given one leads back to a set already passed. */
  public boolean isCyclic(Integer id) {
    Set<Integer> visited = new HashSet<>();
    TradingCalendarRuleSet current = byId.get(id);
    while (current != null) {
      if (!visited.add(current.getId())) {
        return true;
      }
      current = current.getIdExtendsRuleSet() == null ? null : byId.get(current.getIdExtendsRuleSet());
    }
    return false;
  }

  /**
   * Returns a rule set together with every rule set that transitively extends it. A change to the rules of the first
   * changes the closures of all of them.
   *
   * @param id the rule set
   * @return the ids, the given one first
   */
  public Set<Integer> withDescendants(Integer id) {
    Map<Integer, List<Integer>> childrenByParent = new HashMap<>();
    byId.values().stream().filter(ruleSet -> ruleSet.getIdExtendsRuleSet() != null).forEach(ruleSet -> childrenByParent
        .computeIfAbsent(ruleSet.getIdExtendsRuleSet(), _ -> new ArrayList<>()).add(ruleSet.getId()));
    Set<Integer> affected = new LinkedHashSet<>();
    List<Integer> pending = new ArrayList<>();
    pending.add(id);
    while (!pending.isEmpty()) {
      Integer current = pending.removeLast();
      if (affected.add(current) && current != null) {
        pending.addAll(childrenByParent.getOrDefault(current, List.of()));
      }
    }
    return affected;
  }
}
