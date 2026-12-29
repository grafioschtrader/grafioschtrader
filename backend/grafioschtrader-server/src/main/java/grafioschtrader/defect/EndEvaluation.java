package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Stream;

import grafioschtrader.gtnet.PeerListing;

/**
 * Judges the ends that other GTNet instances or a recorded security action give a defective security. The statement of
 * another instance alone proves nothing, because it may be a copy with the same mistake: an end is only recommended
 * when neither the prices and transactions of this installation nor those of any instance or connector contradict it.
 */
final class EndEvaluation {

  /** The last price is often recorded a few days after the last trading day, or the end a few days after it. */
  static final int TOLERANCE_DAYS = 7;

  private EndEvaluation() {
  }

  /**
   * An end as it was stated.
   *
   * @param date    the stated end
   * @param domains the instances that state it, empty for a security action recorded here
   */
  record StatedEnd(LocalDate date, List<String> domains) {
  }

  /**
   * The ends of the instances that no longer carry the security as active.
   *
   * @param peers the answers of the instances, null when none were asked
   * @param today the current day
   * @return one entry per day; empty when an instance has recorded what replaced the security, because recording that
   *         security action ends it as well
   */
  static List<StatedEnd> statedBy(List<PeerListing> peers, LocalDate today) {
    if (peers == null || peers.stream().anyMatch(PeerListing::replaced)) {
      return List.of();
    }
    Map<LocalDate, TreeSet<String>> domains = new TreeMap<>();
    peers.stream().filter(peer -> peer.isEnded(today))
        .forEach(peer -> domains.computeIfAbsent(peer.activeToDate(), _ -> new TreeSet<>()).add(peer.domain()));
    return domains.entrySet().stream().map(e -> new StatedEnd(e.getKey(), List.copyOf(e.getValue()))).toList();
  }

  /**
   * Turns the stated ends into options. Ends that become the same day, because the own last price is later, are one
   * option.
   *
   * @param stated   the stated ends
   * @param local    whether a security action recorded here states them
   * @param endDate  the day on which the security can end when its trading finished on the given one, empty when it
   *                 cannot end before today
   * @param peers    the answers of the instances, null when none were asked
   * @param history  the history connectors a search found, null when there was none
   * @param openHint whether an open hint asks for a successor of the security
   * @return the options, the latest first
   */
  static List<EndOption> evaluate(List<StatedEnd> stated, boolean local,
      Function<LocalDate, Optional<LocalDate>> endDate, List<PeerListing> peers, List<ConnectorOption> history,
      boolean openHint) {
    Map<LocalDate, List<StatedEnd>> byEnd = new TreeMap<>(Comparator.reverseOrder());
    for (StatedEnd statement : stated) {
      endDate.apply(statement.date())
          .ifPresent(end -> byEnd.computeIfAbsent(end, _ -> new ArrayList<>()).add(statement));
    }
    Optional<LocalDate> latestPrice = latestPrice(peers, history);
    return byEnd.entrySet().stream().map(e -> {
      LocalDate end = e.getKey();
      LocalDate latestStated = e.getValue().stream().map(StatedEnd::date).max(LocalDate::compareTo).orElseThrow();
      EndProblem problem = null;
      if (isLater(end, latestStated) || latestPrice.filter(price -> isLater(price, end)).isPresent()) {
        problem = EndProblem.END_LATER_PRICES;
      } else if (byEnd.size() > 1) {
        problem = EndProblem.END_DIFFERENT_DATES;
      } else if (openHint) {
        problem = EndProblem.END_OPEN_HINT;
      }
      return new EndOption(end, local,
          e.getValue().stream().flatMap(statement -> statement.domains().stream()).distinct().sorted().toList(),
          problem);
    }).toList();
  }

  private static boolean isLater(LocalDate day, LocalDate end) {
    return day.isAfter(end.plusDays(TOLERANCE_DAYS));
  }

  /** The newest price any instance has or any connector that could be chosen delivers. */
  private static Optional<LocalDate> latestPrice(List<PeerListing> peers, List<ConnectorOption> history) {
    Stream<LocalDate> ofPeers = peers == null ? Stream.empty() : peers.stream().map(PeerListing::lastPriceDate);
    Stream<LocalDate> ofConnectors = history == null ? Stream.empty()
        : history.stream().filter(option -> option.problem() == null).map(ConnectorOption::lastDate);
    return Stream.concat(ofPeers, ofConnectors).filter(Objects::nonNull).max(LocalDate::compareTo);
  }
}
