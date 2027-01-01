package grafioschtrader.reports;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import grafiosch.types.Language;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import grafioschtrader.reportviews.securitycurrency.WatchlistTreemap;
import grafioschtrader.reportviews.securitycurrency.WatchlistTreemap.SectorBranch;
import grafioschtrader.reportviews.securitycurrency.WatchlistTreemapExcluded;
import grafioschtrader.reportviews.securitycurrency.WatchlistTreemapNode;
import grafioschtrader.types.SectorGroup;
import grafioschtrader.types.WatchlistTreemapNodeType;
import grafioschtrader.types.WatchlistTreemapPeriod;

/**
 * Builds the market map of a watchlist from its loaded stocks. It has no database access, so every rule can be checked
 * with plain objects.
 * <ul>
 * <li>A company listed several times in the watchlist gets one tile: its listing with the newest price.</li>
 * <li>A tile is dropped when its price is more than an hour older than its reference time, the earlier of the newest
 * price of the watchlist and the close of the newest opened session of its exchange. During a session that is the
 * newest price; on a closed market a price from the close stays in, although other connectors date it later. Over a
 * longer period a price may be some days older, because that hardly moves the change.</li>
 * <li>The area is the share count times the price, otherwise the market capitalisation stated by the data source,
 * converted into the main currency of the tenant. The colour stays the change in the currency of the listing.</li>
 * <li>The change of a group is weighted by the capitalisation at the start of the period. That is the current one
 * without the price change, so it needs no historical share count. Weighting by the current capitalisation would favour
 * the winners, by several percentage points from three months on.</li>
 * </ul>
 * A stock that cannot be drawn is returned in the excluded list with its reason.
 */
public final class WatchlistTreemapBuilder {

  static final String REASON_CHANGE_MISSING = "TREEMAP_CHANGE_MISSING";
  static final String REASON_CHANGE_STALE = "TREEMAP_CHANGE_STALE";
  static final String REASON_MARKET_CAP_MISSING = "TREEMAP_MARKET_CAP_MISSING";
  static final String REASON_PRICE_MISSING = "TREEMAP_PRICE_MISSING";
  static final String REASON_START_PRICE_MISSING = "TREEMAP_START_PRICE_MISSING";

  private static final Duration MAX_BEHIND_REFERENCE_DAY = Duration.ofMinutes(60);
  private static final Duration MAX_BEHIND_REFERENCE_PERIOD = Duration.ofDays(4);
  private static final String ROOT_ID = "root";
  private static final String GROUP_PREFIX = "grp/";
  private static final String SECURITY_PREFIX = "sec/";

  /** Newest price first; on equal times the lowest id, so that the choice is stable between two calls. */
  private static final Comparator<Security> NEWEST_LISTING_FIRST = Comparator
      .comparing(Security::getSTimestamp, Comparator.nullsLast(Comparator.reverseOrder()))
      .thenComparing(Security::getIdSecuritycurrency);

  private WatchlistTreemapBuilder() {
  }

  /** A market capitalisation in full units of the stated currency. */
  public record Amount(double value, String currency) {
  }

  /**
   * Everything the market map is calculated from.
   *
   * @param period             period of the price change
   * @param stocks             the active direct stocks of the watchlist, with current price and change
   * @param startPrices        close at the start of the period per security; absent when unknown, unused for one day
   * @param shares             selected share count per security
   * @param marketCaps         market capitalisation stated by the data source per security
   * @param ratesToMain        rate into the main currency per foreign currency; a currency without rate is absent
   * @param closes             close of the newest opened session as UTC time per security; absent when unknown
   * @param heldIds            securities the tenant ever held, with an open or closed transaction
   * @param mainCurrency       main currency of the tenant
   * @param language           language of the labels of the groups
   * @param notApplicableCount instruments of the watchlist that are no active direct stocks
   * @param now                the current time in UTC
   */
  public record Input(WatchlistTreemapPeriod period, List<Security> stocks, Map<Integer, Double> startPrices,
      Map<Integer, Double> shares, Map<Integer, Amount> marketCaps, Map<String, Double> ratesToMain,
      Map<Integer, LocalDateTime> closes, Set<Integer> heldIds, String mainCurrency, Language language,
      int notApplicableCount, LocalDateTime now) {
  }

  private record Tile(Security security, double capMC, double change) {
    /** The capitalisation before the price change, with the current share count and exchange rate. */
    double startCapMC() {
      return capMC / (1 + change / 100);
    }

    String id() {
      return SECURITY_PREFIX + security.getIdSecuritycurrency();
    }
  }

  /** The optional sector view uses the same dominant sector as the position report and a translated group label. */
  public record SectorGrouping(Map<Integer, SectorGroup> bySecurity, Function<SectorGroup, String> label) {
  }

  /**
   * Creates the nodes and the exclusions of the market map.
   *
   * @param input   the loaded values
   * @param sectors sector classification and labels, null when the feature is disabled
   * @return the market map, never null; without nodes when no stock can be drawn
   */
  public static WatchlistTreemap build(Input input, SectorGrouping sectors) {
    List<WatchlistTreemapExcluded> excluded = new ArrayList<>();
    List<Tile> tiles = new ArrayList<>();
    LocalDateTime newest = newestPrice(input);
    for (Security security : oneListingPerIsin(input.stocks())) {
      String reason = reasonWithoutCapitalisation(security, input, newest);
      Tile tile = reason == null ? createTile(security, input) : null;
      if (tile != null) {
        tiles.add(tile);
      } else {
        excluded.add(new WatchlistTreemapExcluded(security.getName(),
            reason != null ? reason : missingValueReason(security, input)));
      }
    }
    return new WatchlistTreemap(input.period(), input.mainCurrency(), input.notApplicableCount(),
        createNodes(tiles, input), excluded, sectors == null ? List.of() : sectorGroups(tiles, sectors));
  }

  /** The newest price time of the stocks, ignoring a time in the future so that it cannot shift the reference. */
  private static LocalDateTime newestPrice(Input input) {
    return input.stocks().stream().map(Security::getSTimestamp).filter(Objects::nonNull)
        .filter(timestamp -> !timestamp.isAfter(input.now())).max(Comparator.naturalOrder()).orElse(input.now());
  }

  private static List<Security> oneListingPerIsin(List<Security> stocks) {
    Set<String> seenIsin = new HashSet<>();
    return stocks.stream().sorted(NEWEST_LISTING_FIRST)
        .filter(
            security -> security.getIsin() == null || security.getIsin().isBlank() || seenIsin.add(security.getIsin()))
        .toList();
  }

  private static String reasonWithoutCapitalisation(Security security, Input input, LocalDateTime newest) {
    if (change(security, input) == null) {
      if (!input.period().hasStartPrice()) {
        return REASON_CHANGE_MISSING;
      }
      return hasPrice(security) ? REASON_START_PRICE_MISSING : REASON_PRICE_MISSING;
    }
    return isFresh(security, input, newest) ? null : REASON_CHANGE_STALE;
  }

  private static boolean hasPrice(Security security) {
    return security.getSLast() != null && security.getSLast() > 0;
  }

  /** @return the change over the period in percent, null when it is unknown or no possible change of a price */
  private static Double change(Security security, Input input) {
    Double change = security.getSChangePercentage();
    if (input.period().hasStartPrice()) {
      Double startPrice = input.startPrices().get(security.getIdSecuritycurrency());
      change = startPrice == null || startPrice <= 0 || !hasPrice(security) ? null
          : (security.getSLast() / startPrice - 1) * 100;
    }
    return change == null || !Double.isFinite(change) || change <= -100 ? null : change;
  }

  private static boolean isFresh(Security security, Input input, LocalDateTime newest) {
    if (security.getSTimestamp() == null) {
      return false;
    }
    LocalDateTime close = input.closes().get(security.getIdSecuritycurrency());
    LocalDateTime reference = close != null && close.isBefore(newest) ? close : newest;
    Duration tolerance = input.period().hasStartPrice() ? MAX_BEHIND_REFERENCE_PERIOD : MAX_BEHIND_REFERENCE_DAY;
    return !security.getSTimestamp().isBefore(reference.minus(tolerance));
  }

  private static Amount marketCap(Security security, Input input) {
    Double shares = input.shares().get(security.getIdSecuritycurrency());
    if (shares != null && hasPrice(security)) {
      return new Amount(shares * security.getSLast(), security.getCurrency());
    }
    return input.marketCaps().get(security.getIdSecuritycurrency());
  }

  private static Double rate(String currency, Input input) {
    if (input.mainCurrency().equals(currency)) {
      return 1.0;
    }
    Double rate = input.ratesToMain().get(currency);
    return rate == null || rate <= 0 || !Double.isFinite(rate) ? null : rate;
  }

  /** @return the tile, or null when the capitalisation or its exchange rate is missing or not a positive amount */
  private static Tile createTile(Security security, Input input) {
    Amount amount = marketCap(security, input);
    Double rate = amount == null ? null : rate(amount.currency(), input);
    if (rate == null) {
      return null;
    }
    double capMC = amount.value() * rate;
    return capMC > 0 && Double.isFinite(capMC) ? new Tile(security, capMC, change(security, input)) : null;
  }

  private static String missingValueReason(Security security, Input input) {
    Amount amount = marketCap(security, input);
    return amount == null || amount.value() <= 0 || rate(amount.currency(), input) != null ? REASON_MARKET_CAP_MISSING
        : REASON_PRICE_MISSING;
  }

  private static List<WatchlistTreemapNode> createNodes(List<Tile> tiles, Input input) {
    if (tiles.isEmpty()) {
      return List.of();
    }
    List<WatchlistTreemapNode> nodes = new ArrayList<>();
    nodes.add(new WatchlistTreemapNode(ROOT_ID, null, WatchlistTreemapNodeType.ROOT, null, 0, totalCap(tiles),
        weightedChange(tiles), null, null, null, null, null));
    for (var group : grouped(tiles, s -> s.getAssetClass().getIdAssetClass())) {
      var stocks = group.getValue();
      String id = GROUP_PREFIX + group.getKey();
      nodes.add(groupNode(id, groupLabel(stocks.getFirst().security().getAssetClass(), input.language()), stocks));
      stocks.forEach(tile -> nodes.add(stockNode(id, tile, input)));
    }
    return nodes;
  }

  private static List<SectorBranch> sectorGroups(List<Tile> tiles, SectorGrouping sectors) {
    List<SectorBranch> branches = new ArrayList<>();
    for (var group : grouped(tiles,
        s -> sectors.bySecurity().getOrDefault(s.getIdSecuritycurrency(), SectorGroup.UNCLASSIFIED))) {
      SectorGroup sector = group.getKey();
      var node = groupNode("sector/" + sector.name(), sectors.label().apply(sector), group.getValue());
      branches.add(new SectorBranch(node, group.getValue().stream().map(Tile::id).toList()));
    }
    return branches;
  }

  /** Both hierarchies put the largest groups and stocks first, retaining the listing order for ties. */
  private static <K> List<Map.Entry<K, List<Tile>>> grouped(List<Tile> tiles, Function<Security, K> key) {
    Map<K, List<Tile>> groups = new LinkedHashMap<>();
    tiles.forEach(tile -> groups.computeIfAbsent(key.apply(tile.security()), _ -> new ArrayList<>()).add(tile));
    groups.values().forEach(group -> group.sort(Comparator.comparingDouble(Tile::capMC).reversed()));
    return groups.entrySet().stream()
        .sorted(Map.Entry.comparingByValue(Comparator.comparingDouble(WatchlistTreemapBuilder::totalCap).reversed()))
        .toList();
  }

  private static WatchlistTreemapNode groupNode(String id, String label, List<Tile> tiles) {
    return new WatchlistTreemapNode(id, ROOT_ID, WatchlistTreemapNodeType.GROUP, label, 0, totalCap(tiles),
        weightedChange(tiles), null, null, null, null, null);
  }

  private static WatchlistTreemapNode stockNode(String groupId, Tile tile, Input input) {
    Security security = tile.security();
    return new WatchlistTreemapNode(tile.id(), groupId, WatchlistTreemapNodeType.SECURITY, security.getName(),
        tile.capMC(), tile.capMC(), DataBusinessHelper.roundPercentage(tile.change()), security.getIdSecuritycurrency(),
        security.getCurrency(), security.getSTimestamp(), security.getResolvedLogo(),
        input.heldIds().contains(security.getIdSecuritycurrency()));
  }

  private static String groupLabel(Assetclass assetclass, Language language) {
    String label = assetclass.getSubCategoryByLanguage(language);
    return label != null ? label : assetclass.getSubCategoryNLS().getMap().values().stream().findFirst().orElse(null);
  }

  private static double totalCap(List<Tile> tiles) {
    return tiles.stream().mapToDouble(Tile::capMC).sum();
  }

  private static double weightedChange(List<Tile> tiles) {
    double startCap = tiles.stream().mapToDouble(Tile::startCapMC).sum();
    return DataBusinessHelper.roundPercentage((totalCap(tiles) / startCap - 1) * 100);
  }
}
