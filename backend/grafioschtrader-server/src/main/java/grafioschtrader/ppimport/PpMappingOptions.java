package grafioschtrader.ppimport;

import static grafioschtrader.ppimport.PpLayout.require;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafioschtrader.dto.PpAnalysisResult.AccountRow;
import grafioschtrader.dto.PpAnalysisResult.ConnectionOptions;
import grafioschtrader.dto.PpAnalysisResult.DepotOptions;
import grafioschtrader.dto.PpAnalysisResult.GroupOptions;
import grafioschtrader.dto.PpAnalysisResult.LayoutOptions;
import grafioschtrader.dto.PpAnalysisResult.Proposal;
import grafioschtrader.dto.PpImportMapping;
import grafioschtrader.dto.PpImportMapping.DepotChoice;
import grafioschtrader.dto.PpImportMapping.Group;

/**
 * Projects the original connected components into editor options. A component receiving another component must stay a
 * root. Changing a merge can invalidate a former settlement or connection, but never changes a PP reference.
 */
final class PpMappingOptions {
  private PpMappingOptions() {
  }

  /**
   * Recompute valid merge targets and account choices.
   *
   * @param proposals original connected components
   * @param mapping   editor state or null for the initial preview
   * @param settled   depots whose bookings all name their cash account, offered without settlement account
   * @return available choices per group and depot
   * @throws grafiosch.exceptions.DataViolationException if a merge references invalid components
   */
  static LayoutOptions derive(List<Proposal> proposals, PpImportMapping mapping, Set<String> settled) {
    var components = new LinkedHashMap<List<String>, Proposal>();
    proposals.forEach(p -> components.put(p.accounts().stream().map(AccountRow::uuid).sorted().toList(), p));
    var choices = new HashMap<List<String>, Group>();
    var previous = new HashMap<String, DepotChoice>();
    if (mapping != null) {
      require(mapping.groups() != null && mapping.depots() != null);
      for (var group : mapping.groups()) {
        require(
            group != null && components.containsKey(group.members()) && choices.put(group.members(), group) == null);
      }
      require(components.size() == choices.size());
      for (var depot : mapping.depots()) {
        require(depot != null && previous.put(depot.uuid(), depot) == null);
      }
    }
    var roots = new LinkedHashMap<List<String>, List<AccountRow>>();
    var receiving = new HashSet<List<String>>();
    components.forEach((members, proposal) -> {
      var target = target(choices.get(members));
      if (target != null) {
        require(components.containsKey(target) && target(choices.get(target)) == null);
        receiving.add(target);
      }
      roots.computeIfAbsent(target == null ? members : target, _ -> new ArrayList<>()).addAll(proposal.accounts());
    });
    var groups = new ArrayList<GroupOptions>();
    for (var members : components.keySet()) {
      var destinations = new ArrayList<ValueKeyHtmlSelectOptions>();
      if (!receiving.contains(members)) {
        for (var root : roots.keySet()) {
          if (!members.equals(root)) {
            destinations.add(new ValueKeyHtmlSelectOptions(root.getFirst(), components.get(root).name()));
          }
        }
      }
      var merge = target(choices.get(members));
      groups.add(new GroupOptions(members.getFirst(), members, merge == null ? null : merge.getFirst(), destinations));
    }
    var depots = new ArrayList<DepotOptions>();
    var connections = new ArrayList<ConnectionOptions>();
    roots.values().forEach(rows -> accounts(rows, previous, depots, connections, settled));
    return new LayoutOptions(groups, depots, connections);
  }

  private static List<String> target(Group group) {
    return group == null || group.merge() == null || group.merge().isEmpty() ? null : group.merge();
  }

  private static void accounts(List<AccountRow> rows, Map<String, DepotChoice> previous, List<DepotOptions> depots,
      List<ConnectionOptions> connections, Set<String> settled) {
    var all = new ArrayList<ValueKeyHtmlSelectOptions>();
    var currencies = new LinkedHashMap<String, List<ValueKeyHtmlSelectOptions>>();
    for (var account : rows) {
      if (!account.depot()) {
        var option = new ValueKeyHtmlSelectOptions(account.uuid(), account.name() + " · " + account.currency());
        all.add(option);
        currencies.computeIfAbsent(account.currency(), _ -> new ArrayList<>()).add(option);
      }
    }
    for (var depot : rows) {
      if (!depot.depot()) {
        continue;
      }
      var old = previous.get(depot.uuid());
      String reference = depot.reference();
      boolean fixed = reference != null && !reference.isBlank();
      var allowed = settled.contains(depot.uuid()) ? List.<ValueKeyHtmlSelectOptions>of()
          : fixed ? all.stream().filter(a -> a.key.equals(reference)).toList() : all;
      String settlement = fixed ? reference : old == null ? null : old.settlement();
      depots.add(new DepotOptions(depot.uuid(), depot.name(),
          allowed.stream().anyMatch(a -> a.key.equals(settlement)) ? settlement : null, allowed));
      currencies.forEach((currency, options) -> {
        if (options.size() > 1) {
          String selected = old == null || old.connected() == null ? null
              : options.stream().map(a -> a.key).filter(old.connected()::contains).findFirst().orElse(null);
          connections.add(new ConnectionOptions(depot.uuid(), depot.name(), currency, selected, options));
        }
      });
    }
  }
}
