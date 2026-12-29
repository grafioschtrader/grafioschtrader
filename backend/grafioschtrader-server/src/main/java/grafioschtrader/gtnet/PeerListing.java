package grafioschtrader.gtnet;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.FeedUse;
import grafioschtrader.types.DistributionFrequency;

/**
 * How another GTNet instance carried a security when it was asked. Stored with the result of a search and read for the
 * corrections of the security. A value the instance did not state, or stated in a way that cannot be trusted, is null.
 *
 * @param domain                the domain of the instance
 * @param activeToDate          its active until date
 * @param lastPriceDate         the day of its newest stored price
 * @param replaced              whether it has recorded an ISIN change or a merger of the security, which says more than
 *                              its end
 * @param lastPriceDelivered    true when a connector delivered the newest price; otherwise it may have been filled in
 * @param mic                   the MIC of its stock exchange
 * @param distributionFrequency how often the security distributes
 * @param noDataSince           the day from which it has marked the security as without price data
 * @param noTradingSince        the day from which it has marked the security as not tradable
 * @param feeds                 its connectors
 */
public record PeerListing(String domain,
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate activeToDate,
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate lastPriceDate, boolean replaced,
    Boolean lastPriceDelivered, String mic, DistributionFrequency distributionFrequency,
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate noDataSince,
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate noTradingSince, List<PeerFeed> feeds) {

  /**
   * A connector of the instance.
   *
   * @param use          what it is used for
   * @param idConnector  the corresponding connector of this instance, null when there is none
   * @param urlExtension the URL extension, null when the connector needs none
   * @param failing      whether the instance itself cannot load with it any more
   */
  public record PeerFeed(FeedUse use, String idConnector, String urlExtension, boolean failing) {
  }

  public PeerListing {
    feeds = feeds == null ? List.of() : List.copyOf(feeds);
  }

  /** Whether the security has ended there before the day. */
  public boolean isEnded(LocalDate day) {
    return activeToDate != null && activeToDate.isBefore(day);
  }

  /** The day of the newest price a connector delivered there, empty when the instance does not state it. */
  public Optional<LocalDate> lastDeliveredPrice() {
    return Boolean.TRUE.equals(lastPriceDelivered) ? Optional.ofNullable(lastPriceDate) : Optional.empty();
  }

  /** The connector the instance loads with, empty when it states none for the use or cannot load with it. */
  public Optional<PeerFeed> workingFeed(FeedUse use) {
    return feeds.stream().filter(feed -> feed.use() == use && !feed.failing()).findFirst();
  }
}
