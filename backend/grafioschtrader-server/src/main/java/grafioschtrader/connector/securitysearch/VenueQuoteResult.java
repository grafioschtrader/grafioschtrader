package grafioschtrader.connector.securitysearch;

import java.util.List;

import grafioschtrader.types.SecuritySearchStatus;

/**
 * Trading venues of an instrument at one provider.
 *
 * @param providerId id of the provider that was asked
 * @param status     outcome; {@link SecuritySearchStatus#NO_MATCH} when the provider lists no venue
 * @param quotes     the venues; empty unless the status is {@link SecuritySearchStatus#OK}
 */
public record VenueQuoteResult(String providerId, SecuritySearchStatus status, List<VenueQuote> quotes) {

  public VenueQuoteResult {
    quotes = List.copyOf(quotes);
  }
}
