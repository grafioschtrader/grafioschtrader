package grafioschtrader.securityaction.research;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import grafioschtrader.dto.RecordedSplit;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.research.SecurityIdentifiers;
import grafioschtrader.service.SecurityActionTerms;
import grafioschtrader.types.SecurityActionStepEvent;

/**
 * Connects the notices of Nasdaq about one security to steps. A notice states only the new CUSIP; the old one is that
 * of the notice before it, or that of the instrument. This holds only when no notice in between is missing, as a search
 * does not find all of them. Two notices are therefore connected only when
 * <ul>
 * <li>no reverse split is recorded between them, and</li>
 * <li>the split of the later one is recorded, or the two CUSIPs follow each other: an issuer raises the number of the
 * issue by ten, one outside of the United States by one.</li>
 * </ul>
 * Otherwise the step is left out, and the case shows a gap instead of a wrong successor.
 */
final class NasdaqNoticeChain {

  /** Characters of a CUSIP that stand for the issuer; the two behind them number its issues. */
  private static final int ISSUER_LENGTH = 6;
  private static final int ISSUE_END = 8;

  private NasdaqNoticeChain() {
  }

  /**
   * What the notices say about an instrument.
   *
   * @param steps       the proved steps in the order of their dates, not necessarily connected
   * @param presentIsin the ISIN after the latest notice, null when none follows the one of the instrument
   */
  record Result(List<SecurityActionStep> steps, String presentIsin) {

    static final Result NONE = new Result(List.of(), null);

    /** Whether it is known what replaced the instrument itself. */
    boolean isFirstStepKnown(Security security) {
      return steps.stream().anyMatch(step -> step.startsAt(security.getIsin(), security.getCurrency()));
    }
  }

  /** An identifier of the security from a day on, with the notice that states it, null for that of the instrument. */
  private record Holder(String cusip, String isin, LocalDate since, NasdaqNotice notice) {
  }

  /** Whether an instrument has a CUSIP and a ticker, by which a notice can be recognized as its own. */
  static boolean canHaveNotices(Security security) {
    return security.getTickerSymbol() != null && !security.getTickerSymbol().isBlank()
        && security.getStockexchange() != null && "US".equals(security.getStockexchange().getCountryCode())
        && security.getIsin() != null && security.getIsin().length() == 12
        && SecurityIdentifiers.isCusip(SecurityIdentifiers.nationalOf(security.getIsin()));
  }

  /**
   * Finds the steps that lead away from an instrument.
   *
   * @param security      the instrument, see {@link #canHaveNotices(Security)}
   * @param created       day on which it was added; its ISIN was valid then
   * @param notices       notices of any security in any order
   * @param reverseSplits the reverse splits recorded for the instrument
   * @return the steps and the present ISIN
   */
  static Result follow(Security security, LocalDate created, Collection<NasdaqNotice> notices,
      List<RecordedSplit> reverseSplits) {
    String own = SecurityIdentifiers.nationalOf(security.getIsin());
    List<NasdaqNotice> ofSecurity = noticesOf(security, own, notices);
    Optional<NasdaqNotice> ownNotice = ofSecurity.stream().filter(notice -> notice.cusip().equals(own)).findFirst();
    LocalDate since = ownNotice.map(NasdaqNotice::date).orElse(created);
    // An earlier notice with another CUSIP contradicts the assumption that the ISIN was valid when it was added
    boolean startKnown = ownNotice.isPresent() || ofSecurity.stream().noneMatch(n -> n.date().isBefore(created));
    Holder holder = new Holder(own, security.getIsin(), since, ownNotice.orElse(null));
    List<SecurityActionStep> steps = new ArrayList<>();
    for (NasdaqNotice notice : ofSecurity) {
      if (notice.cusip().equals(own) || notice.date().isBefore(since)) {
        continue;
      }
      Holder next = new Holder(notice.cusip(),
          SecurityIdentifiers.isinOfSameCountry(notice.cusip(), security.getIsin()), notice.date(), notice);
      if (isDirectSuccessor(holder, notice, reverseSplits, startKnown || holder.notice() != null)) {
        steps.add(step(security, holder, next));
      }
      holder = next;
    }
    return new Result(steps, holder.cusip().equals(own) ? null : holder.isin());
  }

  /** The notices with ticker and issuer of the instrument by date, of several with the same CUSIP the latest. */
  private static List<NasdaqNotice> noticesOf(Security security, String own, Collection<NasdaqNotice> notices) {
    Map<String, NasdaqNotice> byCusip = new LinkedHashMap<>();
    notices.stream()
        .filter(notice -> notice.ticker().equalsIgnoreCase(security.getTickerSymbol().strip())
            && notice.cusip().startsWith(own.substring(0, ISSUER_LENGTH)))
        .sorted(Comparator.comparing(NasdaqNoticeChain::published))
        .forEach(notice -> byCusip.put(notice.cusip(), notice));
    return byCusip.values().stream().sorted(Comparator.comparing(NasdaqNotice::date)).toList();
  }

  /** Orders the numbers of the notices, which count from 1 in every year. */
  private static long published(NasdaqNotice notice) {
    String[] parts = notice.id().substring("ECA".length()).split("-");
    return Long.parseLong(parts[0]) * 100_000 + Long.parseLong(parts[1]);
  }

  private static boolean isDirectSuccessor(Holder holder, NasdaqNotice notice, List<RecordedSplit> reverseSplits,
      boolean holderKnown) {
    int tolerance = SecurityActionTerms.EVENT_SPLIT_DAYS;
    LocalDate from = holder.notice() == null ? holder.since() : holder.since().plusDays(tolerance + 1L);
    boolean otherSplitBetween = reverseSplits.stream()
        .anyMatch(split -> !split.date().isBefore(from) && split.date().isBefore(notice.date().minusDays(tolerance)));
    boolean recorded = reverseSplits.stream()
        .anyMatch(split -> !split.date().isBefore(notice.date().minusDays(tolerance))
            && !split.date().isAfter(notice.date().plusDays(tolerance))
            && notice.hasRatio(split.oldUnits(), split.newUnits()));
    return !otherSplitBetween && (holderKnown && recorded || isNextIssue(holder.cusip(), notice.cusip()));
  }

  private static boolean isNextIssue(String cusip, String next) {
    String issue = cusip.substring(ISSUER_LENGTH, ISSUE_END);
    String nextIssue = next.substring(ISSUER_LENGTH, ISSUE_END);
    if (!(issue + nextIssue).chars().allMatch(Character::isDigit)) {
      return false;
    }
    int difference = Integer.parseInt(nextIssue) - Integer.parseInt(issue);
    return difference == 10 || difference == 1;
  }

  private static SecurityActionStep step(Security security, Holder old, Holder next) {
    NasdaqNotice notice = Objects.requireNonNull(next.notice());
    return new SecurityActionStep(SecurityActionStepEvent.ISIN_CHANGE, notice.date(), old.isin(),
        security.getCurrency(), next.isin(), security.getCurrency(), notice.oldUnits(), notice.newUnits(), null, null,
        List.of(), List.of())
            .withEvidence(old.notice() == null ? List.of(notice.evidenceOfStep())
                : List.of(notice.evidenceOfStep(), old.notice().evidenceOfCusip()));
  }
}
