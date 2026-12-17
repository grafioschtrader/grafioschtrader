package grafioschtrader.ppimport;

import static grafioschtrader.config.LimitKeyConfig.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.service.DailyLimitService;
import grafiosch.service.EntityLimitService;
import grafiosch.types.OperationType;
import grafioschtrader.GlobalConstants;
import grafioschtrader.dto.PpAnalysisResult.Shortfall;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Watchlist;
import grafioschtrader.ppimport.PpClientData.Quote;
import grafioschtrader.reportviews.securitycurrency.SecuritycurrencyLists;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.WatchlistJpaRepository;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.PpFindingCode;

/** Builds a read-only preview and repeats the checks inside the portfolio transaction before writing shared data. */
@Service
class PpWatchlistsAndPrices {
  @Autowired
  private WatchlistJpaRepository watchlists;
  @Autowired
  private HistoryquoteJpaRepository quotes;
  @Autowired
  private SecuritysplitJpaRepository splits;
  @Autowired
  private EntityLimitService limits;
  @Autowired
  private DailyLimitService daily;

  /**
   * One new watchlist.
   *
   * @param name    unique tenant name
   * @param members distinct visible securities
   */
  record ListPlan(String name, List<Security> members) {
  }

  /**
   * Optional changes to persist with the portfolios.
   *
   * @param lists  watchlists to create
   * @param prices missing manual prices
   * @param edits  number of securities charged against the daily limit
   */
  record Plan(List<ListPlan> lists, List<Historyquote> prices, int edits) {
  }

  /**
   * Plan optional writes and check quota availability without consuming it.
   *
   * @param user       authenticated caller
   * @param data       normalized file
   * @param mapped     resolved securities by UUID
   * @param shortfalls collector for insufficient capacity
   * @param report     sink for warnings and errors
   * @param today      calendar day in the caller's zone
   * @return candidate watchlists and missing price rows
   */
  Plan plan(User user, PpClientData data, Map<String, Security> mapped, List<Shortfall> shortfalls,
      PpLedger.Diagnostic report, LocalDate today) {
    var lists = planWatchlists(user, data, mapped, shortfalls, report);
    var prices = new ArrayList<Historyquote>();
    Set<Integer> edits = new HashSet<>();
    Map<Integer, Set<LocalDate>> seen = new HashMap<>();
    for (var instrument : data.instruments()) {
      if (instrument.prices().isEmpty()) {
        continue;
      }
      Security security = mapped.get(instrument.id());
      if (!eligible(user, security)) {
        report.report(false, instrument.name(), PpFindingCode.PRICE_SKIP);
        continue;
      }
      Integer id = security.getId();
      var dates = seen.computeIfAbsent(id, _ -> new HashSet<>());
      var pending = candidates(security, instrument.prices(), today);
      if (!pending.isEmpty()) {
        quotes.findByIdSecuritycurrencyAndDateBetweenOrderByDate(id, pending.firstKey(), pending.lastKey())
            .forEach(q -> dates.add(q.getDate()));
      }
      pending.keySet().removeAll(dates);
      if (pending.isEmpty()) {
        report.report(false, instrument.name(), PpFindingCode.PRICE_NONE);
        continue;
      }
      var history = splits.findByIdSecuritycurrencyOrderBySplitDateAsc(id);
      pending.forEach((date, close) -> prices.add(adjusted(id, date, close, history)));
      dates.addAll(pending.keySet());
      edits.add(id);
      report.report(false, instrument.name() + " × " + report.number(pending.size()), PpFindingCode.PRICE_ADD);
    }
    if (!edits.isEmpty()) {
      try {
        daily.check(user, Security.class.getSimpleName(), edits.size());
      } catch (LimitEntityTransactionException ex) {
        report.report(true, Security.class.getSimpleName(), PpFindingCode.PRICE_LIMIT);
      }
    }
    return new Plan(lists, prices, edits.size());
  }

  private List<ListPlan> planWatchlists(User user, PpClientData data, Map<String, Security> mapped,
      List<Shortfall> shortfalls, PpLedger.Diagnostic report) {
    List<ListPlan> lists = new ArrayList<>();
    if (!data.watches().isEmpty()) {
      var taken = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
      watchlists.findByIdTenantOrderByName(user.getIdTenant()).forEach(w -> taken.add(w.getName()));
      int length = limits.resolve(user, KEY_WATCHLIST_LENGTH).orElse(Integer.MAX_VALUE);
      for (var watch : data.watches()) {
        var list = new ListPlan(PpStructure.unique(watch.name(), taken, GlobalConstants.FIELD_SIZE_MAX_Watchlist_Name),
            members(watch, mapped, report));
        lists.add(list);
        report.report(false, list.name() + " × " + report.number(list.members().size()), PpFindingCode.WATCH_MEMBERS);
        if (list.members().size() > length) {
          shortfalls.add(new Shortfall(list.name(), list.members().size(), length));
        }
      }
      for (var key : List.of(KEY_WATCHLIST, KEY_SECURITIES_CURRENCIES)) {
        int required = key == KEY_WATCHLIST ? lists.size() : lists.stream().mapToInt(l -> l.members().size()).sum();
        if (required > 0 && !limits.fitsWithinLimit(user, key, null, required)) {
          int available = limits.resolve(user, key).orElseThrow() - limits.count(user, key, null);
          shortfalls.add(new Shortfall(key.entityName(), required, Math.max(0, available)));
        }
      }
    }
    return lists;
  }

  /**
   * Resolve and deduplicate watchlist members in source order.
   *
   * @param watch  source watchlist
   * @param mapped resolved securities by UUID
   * @param report sink for missing members
   * @return distinct securities by GT id
   */
  static List<Security> members(PpClientData.Watch watch, Map<String, Security> mapped, PpLedger.Diagnostic report) {
    Map<Integer, Security> distinct = new LinkedHashMap<>();
    for (String uuid : watch.members()) {
      var security = mapped.get(uuid);
      if (security == null) {
        report.report(false, watch.name() + " " + uuid, PpFindingCode.WATCH_SKIP);
      } else {
        distinct.putIfAbsent(security.getId(), security);
      }
    }
    return List.copyOf(distinct.values());
  }

  /**
   * Check whether manual price supplementation is allowed.
   *
   * @param user     authenticated caller
   * @param security mapped security or null
   * @return whether manual updates are permitted
   */
  static boolean eligible(User user, Security security) {
    return security != null && (security.getIdConnectorHistory() == null || security.getIdConnectorHistory().isBlank())
        && !security.isDerivedInstrument() && security.getStockexchange() != null
        && !security.getStockexchange().isNoMarketValue()
        && UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, security);
  }

  /**
   * Collect positive weekday closes within the active period.
   *
   * @param security mapped security
   * @param source   source prices
   * @param today    exclusive upper date
   * @return first qualifying close per day
   */
  static TreeMap<LocalDate, Double> candidates(Security security, List<Quote> source, LocalDate today) {
    var prices = new TreeMap<LocalDate, Double>();
    for (var price : source) {
      var date = price.date();
      if (date.isBefore(today) && date.getDayOfWeek().getValue() <= 5 && price.close() > 0
          && (security.getActiveFromDate() == null || !date.isBefore(security.getActiveFromDate()))
          && (security.getActiveToDate() == null || !date.isAfter(security.getActiveToDate()))) {
        prices.putIfAbsent(date, price.close());
      }
    }
    return prices;
  }

  /**
   * Convert a PP price to the current GT split basis.
   *
   * @param id      GT security id
   * @param date    quote day
   * @param close   unadjusted price
   * @param history GT split history
   * @return manual history row
   */
  static Historyquote adjusted(Integer id, LocalDate date, double close, List<Securitysplit> history) {
    return new Historyquote(id, HistoryquoteCreateType.MANUAL_IMPORTED, date,
        close / Securitysplit.calcSplitFatorForFromDate(history, date));
  }

  /**
   * Persist optional data and record edits in the enclosing import transaction.
   *
   * @param user authenticated caller
   * @param plan rechecked optional changes
   * @return created watchlist ids
   * @throws Exception if a repository rejects a change
   */
  List<Integer> save(User user, Plan plan) throws Exception {
    List<Integer> ids = new ArrayList<>();
    for (var list : plan.lists()) {
      var watch = new Watchlist(user.getIdTenant(), list.name());
      watch.setSecuritycurrencyList(new ArrayList<>());
      var saved = watchlists.saveOnlyAttributes(watch, null, null);
      ids.add(saved.getId());
      if (!list.members().isEmpty()) {
        watchlists.addSecuritycurrenciesToWatchlist(saved.getId(),
            new SecuritycurrencyLists(list.members(), List.of()));
      }
    }
    if (plan.edits() > 0) {
      quotes.saveAll(plan.prices());
      daily.log(user.getIdUser(), Security.class.getSimpleName(), OperationType.UPDATE, plan.edits());
    }
    return ids;
  }
}
