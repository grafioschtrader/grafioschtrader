package grafioschtrader.sector;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

import grafioschtrader.entities.SecuritySectorAttempt;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/**
 * A fund whose issuer no longer knows the product its product link names, to be reported to the creator of the
 * security, which for a private security is its owner.
 *
 * <p>
 * The decision is made per attempt row of one source and dataset. A message is due on the second {@code NOT_FOUND}
 * in a row for the same identity stamp, when an issuer found the fund through its product link or through the ISIN
 * of a product link that proved the issuer. Because {@code NOT_FOUND} is retried only after the refresh interval, a
 * short outage of the issuer never leads to a message. Outages, changed file structures and incomplete files are
 * faults of the issuer or of GT and are never reported, nor is a fund identified by an issuer reference of the
 * administrator.
 *
 * @param idSecuritycurrency the fund
 * @param idUser             recipient: the creator of the security
 * @param name               name of the security
 * @param isin               ISIN of the security, may be null
 * @param productLink        the product link that no longer leads to the fund
 * @param source             issuer source that did not find the fund
 * @param reason             reason recorded with the attempt, for example HTTP 404
 */
public record ProductLinkNotice(Integer idSecuritycurrency, Integer idUser, String name, String isin,
    String productLink, SectorSource source, String reason) {

  /**
   * Decides whether the new attempt asks for a message.
   *
   * @param previous      the attempt row of the same source and dataset before it is overwritten, null for a first
   *                      attempt
   * @param source        source of the new attempt
   * @param outcome       outcome of the new attempt
   * @param method        how the source identified the fund, null when unknown
   * @param identityStamp current identity stamp of the security
   * @return true when the creator has to be told
   */
  public static boolean due(SecuritySectorAttempt previous, SectorSource source, SectorOutcome outcome,
      SectorMatchMethod method, String identityStamp) {
    return outcome == SectorOutcome.NOT_FOUND && source.isIssuer()
        && (method == SectorMatchMethod.PRODUCT_LINK || method == SectorMatchMethod.ISIN) && previous != null
        && previous.getOutcome() == SectorOutcome.NOT_FOUND && Objects.equals(identityStamp, previous.getIdentityStamp())
        && !Objects.equals(identityStamp, previous.getLinkNoticeStamp());
  }

  /**
   * The identity stamp of the last message after the new attempt: the current stamp when a message is due, nothing
   * after a usable answer, otherwise the stamp kept so far.
   *
   * @param previous      the attempt row before it is overwritten, null for a first attempt
   * @param outcome       outcome of the new attempt
   * @param due           result of {@link #due}
   * @param identityStamp current identity stamp of the security
   * @return the stamp to store, null when no message is pending
   */
  public static String noticeStamp(SecuritySectorAttempt previous, SectorOutcome outcome, boolean due,
      String identityStamp) {
    if (due) {
      return identityStamp;
    }
    if (usable(outcome)) {
      return null;
    }
    return previous == null ? null : previous.getLinkNoticeStamp();
  }

  /** Whether the outcome shows that the source delivered a composition. */
  public static boolean usable(SectorOutcome outcome) {
    return outcome == SectorOutcome.VALID || outcome == SectorOutcome.PARTIAL;
  }

  /**
   * Whether a usable answer proves that the product link leads to the fund again: only an issuer that found the fund
   * through its product link or the ISIN it proved can tell.
   */
  public static boolean linkConfirmed(SectorSource source, SectorOutcome outcome, SectorMatchMethod method) {
    return usable(outcome) && source.isIssuer()
        && (method == SectorMatchMethod.PRODUCT_LINK || method == SectorMatchMethod.ISIN);
  }

  /**
   * Groups the notices of one run by recipient, so that every user gets one message. Within a user the funds are
   * ordered by name; a fund reported by several datasets of one source appears once.
   *
   * @param notices the notices of a run
   * @return the notices per user, ordered by user id
   */
  public static Map<Integer, List<ProductLinkNotice>> byUser(List<ProductLinkNotice> notices) {
    return notices.stream()
        .collect(Collectors.groupingBy(ProductLinkNotice::idUser, TreeMap::new,
            Collectors.collectingAndThen(Collectors.toList(),
                list -> list.stream().distinct()
                    .sorted(Comparator.comparing(ProductLinkNotice::name, String.CASE_INSENSITIVE_ORDER))
                    .toList())));
  }
}
