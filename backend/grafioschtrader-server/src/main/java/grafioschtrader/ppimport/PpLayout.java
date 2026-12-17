package grafioschtrader.ppimport;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import grafioschtrader.GlobalConstants;
import grafioschtrader.dto.PpAnalysisResult;
import grafioschtrader.dto.PpAnalysisResult.AccountRow;
import grafioschtrader.dto.PpImportMapping;
import grafioschtrader.dto.PpImportMapping.DepotChoice;
import grafioschtrader.dto.PpImportMapping.Group;
import grafioschtrader.dto.PpImportMapping.Selection;

/** Validates an untrusted mapping against server-derived components before resolving any database references. */
final class PpLayout {
  /** Final portfolios after merging connected components. */
  final List<Group> roots = new ArrayList<>();
  /** Target group for each source depot and cash account. */
  final Map<String, Group> owners = new HashMap<>();
  /** Settlement cash account UUID per depot. */
  final Map<String, String> settlement = new HashMap<>();
  /** Linked depot UUID by cash account. */
  final Map<String, String> connected = new HashMap<>();
  /** Validated choices by depot UUID. */
  final Map<String, DepotChoice> depots = new HashMap<>();
  /** Security mappings by instrument UUID. */
  final Map<String, Selection> selections = new HashMap<>();
  /** Currency by cash account UUID. */
  final Map<String, String> cash = new HashMap<>();
  /** Unique account names within the target group. */
  final Map<String, String> names = new HashMap<>();

  /**
   * Validate mapping decisions and derive the posting accounts.
   *
   * @param data       normalized source
   * @param analysis   fresh analysis for the same file
   * @param mapping    submitted decisions
   * @param currencies supported GT currencies
   * @throws grafiosch.exceptions.DataViolationException if a decision is inconsistent with the source or tenant
   */
  PpLayout(PpClientData data, PpAnalysisResult analysis, PpImportMapping mapping, Set<String> currencies) {
    require(mapping != null && mapping.groups() != null && mapping.depots() != null && mapping.securities() != null);
    var components = new HashSet<List<String>>();
    for (var p : analysis.portfolios()) {
      components.add(p.accounts().stream().map(AccountRow::uuid).sorted().toList());
    }
    var groups = new HashMap<List<String>, Group>();
    for (var g : mapping.groups()) {
      require(g != null && g.members() != null && components.remove(g.members()));
      require(
          g.name() != null && !g.name().isBlank() && g.name().length() <= GlobalConstants.FIELD_SIZE_MAX_Portfolio_Name
              && g.currency() != null && currencies.contains(g.currency()));
      groups.put(g.members(), g);
      if (g.merge() == null || g.merge().isEmpty()) {
        roots.add(g);
      }
    }
    require(components.isEmpty());
    for (Group g : mapping.groups()) {
      Group root = roots.contains(g) ? g : groups.get(g.merge());
      require(root != null && roots.contains(root));
      g.members().forEach(id -> owners.put(id, root));
    }
    data.accounts().forEach(a -> {
      require(currencies.contains(a.currency()));
      cash.put(a.id(), a.currency());
    });
    accounts(data, mapping, analysis);
    securities(mapping, analysis);
  }

  /** Validate omissions against the original snapshot, including on repeat analyses. */
  static Set<String> excluded(PpClientData data, PpImportMapping mapping) {
    Set<String> result = new HashSet<>();
    if (mapping != null && mapping.securities() != null) {
      for (var s : mapping.securities()) {
        require(s != null);
        if (s.excluded())
          require(data.fundCash() && s.uuid() != null && result.add(s.uuid()));
      }
      if (!result.isEmpty())
        require(data.instruments().stream().map(PpClientData.Instrument::id).toList().containsAll(result));
    }
    return result;
  }

  static PpClientData included(PpClientData data, Set<String> excluded) {
    return excluded.isEmpty() ? data
        : data.withBookings(data.bookings().stream().filter(b -> !excluded.contains(b.instrument())).toList(),
            Set.of());
  }

  private void accounts(PpClientData data, PpImportMapping mapping, PpAnalysisResult analysis) {
    var plans = new HashSet<Integer>();
    analysis.options().plans().forEach(p -> plans.add(Integer.valueOf(p.key)));
    for (var choice : mapping.depots()) {
      require(choice != null && plans.contains(choice.plan()) && depots.put(choice.uuid(), choice) == null);
    }
    require(depots.size() == data.depots().size());
    Map<Group, Set<String>> taken = new HashMap<>();
    for (var d : data.depots()) {
      Group group = owners.get(d.id());
      var choice = depots.get(d.id());
      require(choice != null);
      String account = choice.settlement();
      if (!d.reference().isBlank()) {
        require(account == null || account.isBlank() || account.equals(d.reference()));
        account = d.reference();
      }
      if (account != null && !account.isBlank()) {
        require(cash.containsKey(account) && owners.get(account) == group);
        settlement.put(d.id(), account);
      }
      Set<String> used = new HashSet<>();
      if (choice.connected() != null) {
        for (var id : choice.connected()) {
          require(cash.containsKey(id) && owners.get(id) == group && used.add(cash.get(id))
              && connected.put(id, d.id()) == null);
        }
      }
      names.put(d.id(), unique(taken, group, d.name()));
    }
    taken.clear();
    data.accounts().forEach(a -> names.put(a.id(), unique(taken, owners.get(a.id()), a.name())));
    for (var b : data.bookings()) {
      require(b.depot().isBlank() || depots.containsKey(b.depot()));
      if (b.kind() == PpClientData.PpBooking.Kind.CASH_TRANSFER) {
        require(cash.containsKey(b.otherAccount()) && !b.account().equals(b.otherAccount()));
      }
      switch (b.kind()) {
      // A delivery that names its account is settled there; only one without account needs the depot's settlement.
      case INBOUND_DELIVERY, OUTBOUND_DELIVERY -> require(b.account().isBlank() ? settlement.containsKey(b.depot())
          : cash.containsKey(b.account()) && owners.get(b.account()) == owners.get(b.depot()));
      case SECURITY_TRANSFER -> require(settlement.containsKey(b.depot()) && settlement.containsKey(b.otherDepot())
          && !b.depot().equals(b.otherDepot()));
      default -> require(
          cash.containsKey(b.account()) && (data.fundCash() || b.currency().equals(cash.get(b.account()))));
      }
    }
  }

  private String unique(Map<Group, Set<String>> taken, Group group, String name) {
    return PpStructure.unique(name, taken.computeIfAbsent(group, _ -> new TreeSet<>(String.CASE_INSENSITIVE_ORDER)),
        GlobalConstants.FIELD_SIZE_MAX_Securitycashaccount_Name);
  }

  private void securities(PpImportMapping mapping, PpAnalysisResult analysis) {
    for (var s : mapping.securities()) {
      require(s != null && (s.idSecuritycurrency() != null || s.excluded()) && selections.put(s.uuid(), s) == null);
    }
    var remaining = new HashSet<>(selections.keySet());
    for (var instrument : analysis.securities()) {
      var choice = selections.get(instrument.uuid());
      if (choice == null && instrument.watchOnly()) {
        continue;
      }
      remaining.remove(instrument.uuid());
      require(choice != null);
      if (choice.excluded()) {
        require(instrument.excludable());
        continue;
      }
      var split = instrument.split();
      boolean needed = split.original() + split.adjusted() + split.undecided() > 0;
      if (needed && choice.split() == null && instrument.excludable()) {
        selections.put(instrument.uuid(),
            new Selection(choice.uuid(), choice.idSecuritycurrency(), split.proposal(), choice.bond()));
      } else
        require(!needed || choice.split() != null);
      require(instrument.bond() == (choice.bond() != null));
    }
    require(remaining.isEmpty());
  }

  /**
   * Enforce one mapping invariant.
   *
   * @param condition condition that must hold
   * @throws grafiosch.exceptions.DataViolationException on a failed check
   */
  static void require(boolean condition) {
    if (!condition) {
      throw PpFileReader.invalid("mapping");
    }
  }
}
