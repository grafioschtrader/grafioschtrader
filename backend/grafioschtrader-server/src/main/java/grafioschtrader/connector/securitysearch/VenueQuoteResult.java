package grafioschtrader.connector.securitysearch;

import java.util.List;

import grafioschtrader.dto.OtherListing;
import grafioschtrader.types.SecuritySearchStatus;

/**
 * Trading venues of an instrument at one provider.
 *
 * @param providerId   id of the provider that was asked
 * @param status       outcome; {@link SecuritySearchStatus#NO_MATCH} when the provider lists no venue
 * @param quotes       the venues; empty unless the status is {@link SecuritySearchStatus#OK}
 * @param otherListing the security under another ISIN when the provider answers with one, otherwise null
 */
public record VenueQuoteResult(String providerId, SecuritySearchStatus status, List<VenueQuote> quotes,
    OtherListing otherListing) {

  public VenueQuoteResult {
    quotes = List.copyOf(quotes);
  }

  /** A result without another listing. */
  public VenueQuoteResult(String providerId, SecuritySearchStatus status, List<VenueQuote> quotes) {
    this(providerId, status, quotes, null);
  }

  /** The answer of a provider that lists the instrument under the requested ISIN, or not at all. */
  static VenueQuoteResult of(String providerId, List<VenueQuote> quotes) {
    return new VenueQuoteResult(providerId, quotes.isEmpty() ? SecuritySearchStatus.NO_MATCH : SecuritySearchStatus.OK,
        quotes);
  }
}
