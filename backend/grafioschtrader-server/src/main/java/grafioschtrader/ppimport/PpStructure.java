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

import grafioschtrader.GlobalConstants;
import grafioschtrader.dto.PpAnalysisResult.AccountRow;
import grafioschtrader.dto.PpAnalysisResult.Proposal;
import grafioschtrader.ppimport.PpClientData.Account;
import grafioschtrader.ppimport.PpClientData.Depot;
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;
import grafioschtrader.types.PpFindingCode;

/** Reference accounts and trades constrain which accounts must remain together. */
final class PpStructure {
  private final Map<String, List<String>> edges = new LinkedHashMap<>();
  private final Map<String, Account> cash = new HashMap<>();
  private final Map<String, Depot> depots = new HashMap<>();
  private final Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
  /** Source portfolio by node, for sources that name it instead of linking accounts by reference. */
  private final Map<String, String> groups = new HashMap<>();
  private final PpClientData data;
  private final PpLedger ledger;
  private final PpLedger.Diagnostic diagnostic;

  /**
   * Connect custody and cash accounts through references and bookings.
   *
   * @param data       source file
   * @param existing   reserved tenant portfolio names
   * @param ledger     validated cash projections
   * @param diagnostic sink for structural findings
   */
  PpStructure(PpClientData data, List<String> existing, PpLedger ledger, PpLedger.Diagnostic diagnostic) {
    this.data = data;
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
    data.accounts().forEach(a -> group(a.id(), a.group()));
    data.depots().forEach(d -> group(d.id(), d.group()));
  }

  /** Chain all members of one source portfolio, so that they form one component whatever their bookings. */
  private void group(String id, String group) {
    if (group == null) {
      return;
    }
    String previous = groups.entrySet().stream().filter(e -> e.getValue().equals(group)).map(Map.Entry::getKey)
        .findFirst().orElse(null);
    groups.put(id, group);
    if (previous != null) {
      edges.get(id).add(previous);
      edges.get(previous).add(id);
    }
  }

  private void node(String id) {
    if (id.isBlank() || edges.put(id, new ArrayList<>()) != null) {
      throw PpFileReader.invalid("unknown.format");
    }
  }

  private void connect(String depot, String account) {
    if (!depots.containsKey(depot) || !cash.containsKey(account)) {
      diagnostic.report(true, depot, PpFindingCode.REFERENCE);
      return;
    }
    edges.get(depot).add(account);
    edges.get(account).add(depot);
  }

  /**
   * Suggest a portfolio for each connected component.
   *
   * @param base PP reporting currency
   * @return candidate groups and settlement choices
   */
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
        String source = diagnostic.date(b.date()) + " " + b.kind() + " " + b.id();
        if ((first == null || first.isAfter(b.exDate() == null ? b.date() : b.exDate()))
            && !references.contains(b.account())) {
          diagnostic.report(true, source, PpFindingCode.DIVIDEND_NO_SECURITYACCOUNT);
        }
        if (b.shares() == 0 && (first == null || first.isAfter(b.date()))) {
          diagnostic.report(true, source, PpFindingCode.DIVIDEND_NO_HOLDING);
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
        rows.add(new AccountRow(id,
            unique(name(a.name()), cashNames, GlobalConstants.FIELD_SIZE_MAX_Securitycashaccount_Name), false,
            a.currency(), ledger.openAccounts.contains(id) ? null : ledger.balances.getOrDefault(id, 0d),
            ledger.negative.contains(id), a.retired(), null, data.platforms().get(id),
            ledger.completion == null || ledger.openAccounts.contains(id) ? null : ledger.completion.summary(id)));
        if (rows.getLast().completion() != null && !rows.getLast().completion().equals(PpCashCompletion.EMPTY))
          diagnostic.report(false, a.name(), PpFindingCode.FUNDING);
        if (ledger.negative.contains(id)) {
          diagnostic.report(false, a.name(), PpFindingCode.NEGATIVE);
        }
      } else {
        Depot d = depots.get(id);
        if (firstDepot == null) {
          firstDepot = name(d.name());
        }
        rows.add(new AccountRow(id,
            unique(name(d.name()), depotNames, GlobalConstants.FIELD_SIZE_MAX_Securitycashaccount_Name), true, null,
            null, false, d.retired(), d.reference(), data.platforms().get(d.reference()), null));
      }
      var row = rows.getLast();
      if (row.retired() && !ledger.used.contains(id)) {
        diagnostic.report(false, row.name(), PpFindingCode.RETIRED);
      }
    }
    String group = ids.stream().map(groups::get).filter(g -> g != null).findFirst().orElse(null);
    String name = unique(group != null ? group : firstDepot == null ? rows.getFirst().name() : firstDepot, names,
        GlobalConstants.FIELD_SIZE_MAX_Portfolio_Name);
    frequencies.forEach((currency, count) -> {
      if (count > 1) {
        diagnostic.report(false, name + " " + currency, PpFindingCode.MULTIPLE);
      }
    });
    String frequent = frequencies.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey)
        .orElse(null);
    return new Proposal(name, base, frequent, rows);
  }

  /**
   * Reserve a distinct name, leaving room for a numeric suffix when necessary.
   *
   * @param raw       requested name
   * @param taken     reserved names, updated in place
   * @param maxLength target entity field length
   * @return the reserved display name
   */
  private String name(String value) {
    return value.isBlank() ? data.notePrefix() : value;
  }

  static String unique(String raw, Set<String> taken, int maxLength) {
    String name = raw.isBlank() ? "PP" : raw.strip();
    for (int n = 1;; n++) {
      String suffix = n == 1 ? "" : " " + n;
      int end = Math.min(maxLength - suffix.length(), name.length());
      // Bean Validation measures UTF-16 code units. Never split a supplementary character.
      if (end > 0 && Character.isHighSurrogate(name.charAt(end - 1))) {
        end--;
      }
      String candidate = name.substring(0, end).stripTrailing() + suffix;
      if (taken.add(candidate)) {
        return candidate;
      }
    }
  }
}
