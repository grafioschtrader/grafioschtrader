package grafioschtrader.ppimport;

import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import grafioschtrader.dto.PpAnalysisResult.AccountRow;
import grafioschtrader.dto.PpAnalysisResult.Proposal;
import grafioschtrader.ppimport.PpClientData.Account;
import grafioschtrader.ppimport.PpClientData.Depot;
import grafioschtrader.ppimport.PpWire.Entry.Kind;

/** Reference accounts and trades constrain which accounts must remain together. */
final class PpStructure {
  private final Map<String, List<String>> edges = new LinkedHashMap<>();
  private final Map<String, Account> cash = new HashMap<>();
  private final Map<String, Depot> depots = new HashMap<>();
  private final Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
  private final PpLedger ledger;
  private final PpLedger.Diagnostic diagnostic;

  PpStructure(PpClientData data, List<String> existing, PpLedger ledger, PpLedger.Diagnostic diagnostic) {
    this.ledger = ledger;
    this.diagnostic = diagnostic;
    names.addAll(existing);
    data.accounts().forEach(a -> {
      node(a.id());
      cash.put(a.id(), a);
    });
    data.depots().forEach(d -> {
      node(d.id());
      depots.put(d.id(), d);
      if (!d.reference().isBlank()) {
        connect(d.id(), d.reference());
      }
    });
    data.bookings().stream().filter(b -> b.kind() == Kind.PURCHASE || b.kind() == Kind.SALE)
        .forEach(b -> connect(b.depot(), b.account()));
  }

  private void node(String id) {
    if (id.isBlank() || edges.put(id, new ArrayList<>()) != null) {
      throw PpFileReader.invalid("unknown.format");
    }
  }

  private void connect(String depot, String account) {
    if (!depots.containsKey(depot) || !cash.containsKey(account)) {
      diagnostic.report(true, depot, "reference");
      return;
    }
    edges.get(depot).add(account);
    edges.get(account).add(depot);
  }

  List<Proposal> proposals(String base) {
    var result = new ArrayList<Proposal>();
    var visited = new HashSet<String>();
    for (String id : edges.keySet()) {
      if (visited.add(id)) {
        var queue = new ArrayDeque<String>();
        queue.add(id);
        var component = new ArrayList<String>();
        while (!queue.isEmpty()) {
          String current = queue.remove();
          component.add(current);
          edges.get(current).stream().filter(visited::add).forEach(queue::add);
        }
        result.add(proposal(component, base));
      }
    }
    checkDividends(result);
    return result;
  }

  /** A split choice can change the number of units, but cannot supply a missing acquisition or depot. */
  private void checkDividends(List<Proposal> proposals) {
    Map<String, Proposal> owner = new HashMap<>();
    proposals.forEach(p -> p.accounts().forEach(a -> owner.put(a.uuid(), p)));
    Set<String> references = new HashSet<>(ledger.references.values());
    for (var bookings : ledger.byInstrument.values()) {
      Map<String, LocalDate> firstAcquisition = new HashMap<>();
      for (var b : bookings) {
        String depot = switch (b.kind()) {
          case PURCHASE, INBOUND_DELIVERY -> b.depot();
          case SECURITY_TRANSFER -> b.otherDepot();
          default -> "";
        };
        if (owner.containsKey(depot) && b.shares() > 0) {
          firstAcquisition.putIfAbsent(owner.get(depot).name(), b.date());
        }
      }
      for (var b : bookings) {
        if (b.kind() != Kind.DIVIDEND || !owner.containsKey(b.account())) {
          continue;
        }
        LocalDate first = firstAcquisition.get(owner.get(b.account()).name());
        String source = b.date() + " " + b.kind() + " " + b.id();
        if ((first == null || first.isAfter(b.exDate() == null ? b.date() : b.exDate()))
            && !references.contains(b.account())) {
          diagnostic.report(true, source, "dividend.no.securityaccount");
        }
        if (b.shares() == 0 && (first == null || first.isAfter(b.date()))) {
          diagnostic.report(true, source, "dividend.no.holding");
        }
      }
    }
  }

  private Proposal proposal(List<String> ids, String base) {
    var cashNames = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
    var depotNames = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
    var frequencies = new LinkedHashMap<String, Integer>();
    var rows = new ArrayList<AccountRow>();
    String firstDepot = null;
    for (String id : ids) {
      Account a = cash.get(id);
      if (a != null) {
        frequencies.merge(a.currency(), 1, Integer::sum);
        rows.add(new AccountRow(id, unique(a.name(), cashNames), false, a.currency(),
            ledger.balances.getOrDefault(id, 0d), ledger.negative.contains(id), a.retired()));
        if (ledger.negative.contains(id)) {
          diagnostic.report(false, a.name(), "negative");
        }
      } else {
        Depot d = depots.get(id);
        if (firstDepot == null) {
          firstDepot = d.name();
        }
        rows.add(new AccountRow(id, unique(d.name(), depotNames), true, null, null, false, d.retired()));
      }
      var row = rows.getLast();
      if (row.retired() && !ledger.used.contains(id)) {
        diagnostic.report(false, row.name(), "retired");
      }
    }
    String name = unique(firstDepot == null ? rows.getFirst().name() : firstDepot, names);
    frequencies.forEach((currency, count) -> {
      if (count > 1) {
        diagnostic.report(false, name + " " + currency, "multiple");
      }
    });
    String frequent = frequencies.entrySet().stream().max(Map.Entry.comparingByValue())
        .map(Map.Entry::getKey).orElse(null);
    return new Proposal(name, base, frequent, rows);
  }

  private static String unique(String raw, Set<String> taken) {
    String name = raw.isBlank() ? "PP" : raw.strip();
    for (int n = 1; ; n++) {
      String suffix = n == 1 ? "" : " " + n;
      int end = name.offsetByCodePoints(0, Math.min(25 - suffix.length(), name.codePointCount(0, name.length())));
      String candidate = name.substring(0, end).stripTrailing() + suffix;
      if (taken.add(candidate)) {
        return candidate;
      }
    }
  }
}
