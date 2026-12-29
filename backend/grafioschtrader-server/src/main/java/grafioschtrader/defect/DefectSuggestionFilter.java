package grafioschtrader.defect;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.PeerListing;
import grafioschtrader.gtnet.PeerListing.PeerFeed;
import grafioschtrader.gtnet.model.ConnectorHint.ConnectorCapability;
import grafioschtrader.gtnet.model.MergerGtnetDTO;
import grafioschtrader.gtnet.model.SecurityActionGtnetDTO;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.FeedUse;
import grafioschtrader.types.DefectCause;
import grafioschtrader.types.SecurityActionType;

/**
 * Turns the answers of a GTNet security lookup into corrections for the defects of one public security. Only what this
 * instance could save and what works at the supplying instance is suggested; equal suggestions of several instances
 * become one with all their domains.
 *
 * <p>
 * A hit counts only when its currency, and for a security with ISIN also its ISIN, equals that of the security, so a
 * peer that found another instrument by its ticker contributes nothing. For a connector field the suggestion is the
 * locally matched connector of that field with its URL extension. It is left out when this instance would not accept
 * the connector, when it equals the defective pair, or when the supplying instance has exhausted its retries with it.
 * For the product link the suggestion is the link of the supplying instance when it differs from the broken one. URL
 * extensions and links are compared trimmed, and an empty text equals none.
 * </p>
 */
public final class DefectSuggestionFilter {

  /** Decides whether this instance would save a connector in a field of the security. */
  @FunctionalInterface
  public interface LocalConnectors {
    /**
     * @param field       the connector field
     * @param idConnector the connector id of this instance matched from a hint of a peer
     * @return true when the connector is activated, supports the field and is accepted for the security
     */
    boolean accepts(DefectField field, String idConnector);
  }

  /** The retry limits of this instance; a limit of 0 or less never excludes a connector. */
  public record RetryLimits(int history, int intra, int dividend, int split) {
    int of(DefectField field) {
      return switch (field) {
      case ID_CONNECTOR_HISTORY -> history;
      case ID_CONNECTOR_INTRA -> intra;
      case ID_CONNECTOR_DIVIDEND -> dividend;
      case ID_CONNECTOR_SPLIT -> split;
      case PRODUCT_LINK -> 0;
      };
    }
  }

  private DefectSuggestionFilter() {
  }

  /**
   * Builds the suggestions for all defects of the security.
   *
   * @param security the defective public security
   * @param defects  its defects
   * @param hits     the answers of the GTNet lookup with their locally matched connectors
   * @param local    which connectors this instance would save
   * @param limits   the retry limits of this instance
   * @return the suggestions in the order of the defects, each with the domains that offer it
   */
  public static List<DefectSuggestion> suggest(Security security, List<InstrumentDefect> defects,
      List<SecurityGtnetLookupDTO> hits, LocalConnectors local, RetryLimits limits) {
    List<SecurityGtnetLookupDTO> sameSecurity = hits.stream().filter(hit -> sameSecurity(security, hit)).toList();
    Map<List<String>, Set<String>> sources = new LinkedHashMap<>();
    for (InstrumentDefect defect : defects) {
      DefectField.fromColumn(defect.field).ifPresent(field -> {
        for (SecurityGtnetLookupDTO hit : sameSecurity) {
          List<String> key = field.isConnectorField() ? connectorSuggestion(security, defect, field, hit, local, limits)
              : productLinkSuggestion(security, defect, hit);
          if (key != null) {
            sources.computeIfAbsent(key, _ -> new LinkedHashSet<>()).add(hit.getSourceDomain());
          }
        }
      });
    }
    List<DefectSuggestion> suggestions = new ArrayList<>();
    sources.forEach((key, domains) -> suggestions
        .add(new DefectSuggestion(key.get(0), new ArrayList<>(domains), key.get(1), key.get(2), key.get(3))));
    return suggestions;
  }

  /**
   * Builds the suggestions that replace or end the security as a whole, independent of a particular defect: the
   * security actions and mergers other instances recorded and this instance lacks, and otherwise an earlier active
   * until date that other instances set. Equal actions of several instances become one suggestion; their notes do not
   * count for the comparison, and the note of the first instance is kept. Actions that differ in anything else, such as
   * the date or the new ISIN, stay separate suggestions, as do different active until dates. A merger of this instance
   * on the security suppresses every merger suggestion whatever its date, because a security has at most one merger.
   *
   * @param security              the defective public security
   * @param hits                  the answers of the GTNet lookup
   * @param recordedLocally       tells whether this instance already has an ISIN change or spin-off, by type, old ISIN
   *                              and action date
   * @param mergerRecordedLocally whether this instance already has a merger of the security
   * @param today                 the current day; only an active until date before it is suggested
   * @return the security action and merger suggestions together in the order of their action dates, or else the active
   *         until date suggestions
   */
  public static List<DefectSuggestion> suggestReplacements(Security security, List<SecurityGtnetLookupDTO> hits,
      Predicate<SecurityActionGtnetDTO> recordedLocally, boolean mergerRecordedLocally, LocalDate today) {
    List<SecurityGtnetLookupDTO> sameSecurity = hits.stream().filter(hit -> sameSecurity(security, hit)).toList();
    List<Dated> actions = new ArrayList<>(grouped(sameSecurity, SecurityGtnetLookupDTO::getSecurityActions,
        recordedLocally, DefectSuggestionFilter::withoutNote, SecurityActionGtnetDTO::actionDate,
        DefectSuggestion::ofSecurityAction));
    if (!mergerRecordedLocally) {
      actions.addAll(grouped(sameSecurity, SecurityGtnetLookupDTO::getMergers, _ -> false, MergerGtnetDTO::withoutNote,
          MergerGtnetDTO::actionDate, DefectSuggestion::ofMerger));
    }
    if (!actions.isEmpty()) {
      return actions.stream().sorted(Comparator.comparing(Dated::date, Comparator.nullsLast(Comparator.naturalOrder())))
          .map(Dated::suggestion).toList();
    }
    Map<LocalDate, Set<String>> dateSources = new LinkedHashMap<>();
    for (SecurityGtnetLookupDTO hit : sameSecurity) {
      LocalDate peerEnd = hit.getActiveToDate();
      if (peerEnd != null && peerEnd.isBefore(today)
          && (security.getActiveToDate() == null || peerEnd.isBefore(security.getActiveToDate()))) {
        addDomain(dateSources.computeIfAbsent(peerEnd, _ -> new LinkedHashSet<>()), hit);
      }
    }
    return dateSources.entrySet().stream().sorted(Map.Entry.comparingByKey())
        .map(e -> DefectSuggestion.ofActiveToDate(e.getKey(), new ArrayList<>(e.getValue()))).toList();
  }

  /** A suggestion with the action date it is ordered by. */
  private record Dated(LocalDate date, DefectSuggestion suggestion) {
  }

  /**
   * Turns the actions of all instances into one suggestion per distinct action, with the domains of the instances that
   * recorded it and the note of the first of them.
   *
   * @param hits     the answers of the instances
   * @param items    the actions of one answer
   * @param recorded whether this instance already has the action
   * @param key      the action without its note, as which equal actions compare
   * @param date     the action date
   * @param create   the suggestion for an action and its domains
   * @return the suggestions in the order the actions first appear
   */
  private static <T> List<Dated> grouped(List<SecurityGtnetLookupDTO> hits,
      Function<SecurityGtnetLookupDTO, List<T>> items, Predicate<T> recorded, UnaryOperator<T> key,
      Function<T, LocalDate> date, BiFunction<T, List<String>, DefectSuggestion> create) {
    Map<T, T> firstOfKey = new LinkedHashMap<>();
    Map<T, Set<String>> sources = new LinkedHashMap<>();
    for (SecurityGtnetLookupDTO hit : hits) {
      for (T item : items.apply(hit)) {
        if (!recorded.test(item)) {
          T itemKey = key.apply(item);
          firstOfKey.putIfAbsent(itemKey, item);
          addDomain(sources.computeIfAbsent(itemKey, _ -> new LinkedHashSet<>()), hit);
        }
      }
    }
    return sources.entrySet().stream().map(e -> {
      T first = firstOfKey.get(e.getKey());
      return new Dated(date.apply(first), create.apply(first, new ArrayList<>(e.getValue())));
    }).toList();
  }

  private static SecurityActionGtnetDTO withoutNote(SecurityActionGtnetDTO a) {
    return new SecurityActionGtnetDTO(a.actionType(), a.actionDate(), a.isinOld(), a.isinNew(), a.currencyNew(),
        a.fromFactor(), a.toFactor(), a.fractionPrice(), null, a.allotments() == null ? List.of() : a.allotments());
  }

  private static void addDomain(Set<String> domains, SecurityGtnetLookupDTO hit) {
    if (hit.getSourceDomain() != null) {
      domains.add(hit.getSourceDomain());
    }
  }

  /**
   * Reads from the answers how each instance carries the security.
   *
   * @param security the defective public security
   * @param hits     the answers of the GTNet lookup with their locally matched connectors
   * @param limits   the retry limits of this instance, because the answers do not state those of the other one
   * @return one entry per answer about the same security
   */
  static List<PeerListing> listings(Security security, List<SecurityGtnetLookupDTO> hits, RetryLimits limits) {
    return hits.stream().filter(hit -> hit.getSourceDomain() != null && sameSecurity(security, hit))
        .map(hit -> new PeerListing(hit.getSourceDomain(), hit.getActiveToDate(), toDate(hit.getHistoryMaxDate()),
            !hit.getMergers().isEmpty() || hit.getSecurityActions().stream()
                .anyMatch(action -> action.actionType() == SecurityActionType.ISIN_CHANGE),
            null, DefectField.trimToNull(hit.getStockexchangeMic()), hit.getDistributionFrequency(), null, null,
            feeds(hit, limits)))
        .toList();
  }

  private static List<PeerFeed> feeds(SecurityGtnetLookupDTO hit, RetryLimits limits) {
    List<PeerFeed> feeds = new ArrayList<>();
    addFeed(feeds, hit, FeedUse.HISTORY, ConnectorCapability.HISTORY, DefectField.ID_CONNECTOR_HISTORY, limits);
    addFeed(feeds, hit, FeedUse.INTRADAY, ConnectorCapability.INTRADAY, DefectField.ID_CONNECTOR_INTRA, limits);
    addFeed(feeds, hit, FeedUse.DIVIDEND, ConnectorCapability.DIVIDEND, DefectField.ID_CONNECTOR_DIVIDEND, limits);
    return feeds;
  }

  private static void addFeed(List<PeerFeed> feeds, SecurityGtnetLookupDTO hit, FeedUse use,
      ConnectorCapability capability, DefectField field, RetryLimits limits) {
    if (hit.getConnectorHints() != null && hit.getConnectorHints().stream()
        .anyMatch(hint -> hint.getCapabilities() != null && hint.getCapabilities().contains(capability))) {
      feeds.add(new PeerFeed(use, DefectField.trimToNull(matchedConnector(hit, field)),
          DefectField.trimToNull(matchedUrlExtension(hit, field)), isExhausted(hit, field, limits)));
    }
  }

  private static boolean isExhausted(SecurityGtnetLookupDTO hit, DefectField field, RetryLimits limits) {
    int limit = limits.of(field);
    Short retry = peerRetry(hit, field);
    return limit > 0 && retry != null && retry >= limit;
  }

  private static LocalDate toDate(String day) {
    try {
      return day == null ? null : LocalDate.parse(day);
    } catch (DateTimeParseException _) {
      return null;
    }
  }

  private static boolean sameSecurity(Security security, SecurityGtnetLookupDTO hit) {
    String isin = DefectField.trimToNull(security.getIsin());
    return Objects.equals(security.getCurrency(), hit.getCurrency())
        && (isin == null || isin.equalsIgnoreCase(DefectField.trimToNull(hit.getIsin())));
  }

  /** @return the key (field, connector, URL extension, product link) of the suggestion, or null for none */
  private static List<String> connectorSuggestion(Security security, InstrumentDefect defect, DefectField field,
      SecurityGtnetLookupDTO hit, LocalConnectors local, RetryLimits limits) {
    String connector = DefectField.trimToNull(matchedConnector(hit, field));
    if (connector == null || !local.accepts(field, connector)) {
      return null;
    }
    String urlExtension = DefectField.trimToNull(matchedUrlExtension(hit, field));
    boolean removed = defect.cause == DefectCause.CONNECTOR_REMOVED;
    String defectiveConnector = removed ? defect.oldValue : field.getValue(security);
    String defectiveExtension = removed ? defect.oldUrlExtend : field.getUrlExtend(security);
    if (connector.equals(DefectField.trimToNull(defectiveConnector))
        && Objects.equals(urlExtension, DefectField.trimToNull(defectiveExtension))) {
      return null;
    }
    if (isExhausted(hit, field, limits)) {
      return null;
    }
    return listOf(field.getColumn(), connector, urlExtension, null);
  }

  private static List<String> productLinkSuggestion(Security security, InstrumentDefect defect,
      SecurityGtnetLookupDTO hit) {
    String link = DefectField.trimToNull(hit.getProductLink());
    String broken = DefectField.trimToNull(defect.oldValue != null ? defect.oldValue : security.getProductLink());
    return link == null || link.equals(broken) ? null : listOf(defect.field, null, null, link);
  }

  /** A list that allows null elements, as the key of a suggestion. */
  private static List<String> listOf(String field, String connector, String urlExtension, String productLink) {
    List<String> key = new ArrayList<>(4);
    key.add(field);
    key.add(connector);
    key.add(urlExtension);
    key.add(productLink);
    return key;
  }

  private static String matchedConnector(SecurityGtnetLookupDTO hit, DefectField field) {
    return switch (field) {
    case ID_CONNECTOR_HISTORY -> hit.getMatchedHistoryConnector();
    case ID_CONNECTOR_INTRA -> hit.getMatchedIntraConnector();
    case ID_CONNECTOR_DIVIDEND -> hit.getMatchedDividendConnector();
    case ID_CONNECTOR_SPLIT -> hit.getMatchedSplitConnector();
    case PRODUCT_LINK -> null;
    };
  }

  private static String matchedUrlExtension(SecurityGtnetLookupDTO hit, DefectField field) {
    return switch (field) {
    case ID_CONNECTOR_HISTORY -> hit.getMatchedHistoryUrlExtension();
    case ID_CONNECTOR_INTRA -> hit.getMatchedIntraUrlExtension();
    case ID_CONNECTOR_DIVIDEND -> hit.getMatchedDividendUrlExtension();
    case ID_CONNECTOR_SPLIT -> hit.getMatchedSplitUrlExtension();
    case PRODUCT_LINK -> null;
    };
  }

  private static Short peerRetry(SecurityGtnetLookupDTO hit, DefectField field) {
    return switch (field) {
    case ID_CONNECTOR_HISTORY -> hit.getRetryHistoryLoad();
    case ID_CONNECTOR_INTRA -> hit.getRetryIntraLoad();
    case ID_CONNECTOR_DIVIDEND -> hit.getRetryDividendLoad();
    case ID_CONNECTOR_SPLIT -> hit.getRetrySplitLoad();
    case PRODUCT_LINK -> null;
    };
  }
}
