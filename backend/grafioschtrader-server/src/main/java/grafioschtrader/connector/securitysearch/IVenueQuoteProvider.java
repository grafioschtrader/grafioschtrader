package grafioschtrader.connector.securitysearch;

/**
 * A data provider that is no exchange itself but lists the trading venues of an instrument, each with the day of its
 * last price. That day tells a venue at which the instrument is still traded from one that has stopped quoting it.
 */
public interface IVenueQuoteProvider {

  /** Short id of the provider, the one of {@link ISecuritySearchProvider#getProviderId()}. */
  String getProviderId();

  /**
   * Lists the trading venues of an instrument in every currency. Off-exchange quotes and net asset values are left out.
   * Like a search this never throws; a failure becomes the status of the result. A provider that answers with another
   * ISIN lists no venue, but the result names this listing.
   *
   * @param isin         a valid ISIN
   * @param preferredMic MIC that decides a code standing for several exchanges, e.g. Nasdaq Basic; may be null
   * @return the venues with the status of the request
   */
  VenueQuoteResult venueQuotes(String isin, String preferredMic);
}
