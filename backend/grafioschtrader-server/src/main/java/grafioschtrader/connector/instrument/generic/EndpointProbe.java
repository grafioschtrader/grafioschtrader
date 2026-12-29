package grafioschtrader.connector.instrument.generic;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import grafioschtrader.entities.Historyquote;

/**
 * What one request to an endpoint of a generic connector returned and what the connector read from it. A failure is
 * part of the result, so that the address, the status and the response stay visible when the response cannot be read.
 *
 * @param from           first requested day, null for an endpoint without dates
 * @param url            the requested URL with the API key hidden
 * @param finalHost      the host that answered after redirects, null without an answer
 * @param status         HTTP status, 0 without an answer
 * @param contentType    media type of the answer, may be null
 * @param body           the answer as text, null without an answer
 * @param durationMillis duration of the request and of reading the answer
 * @param delivered      history rows with a readable date in the order of the provider, before the endpoint options.
 *                       The rows are the same objects as those of {@code usable}, so their prices may already be
 *                       converted
 * @param usable         history rows as loading the prices would store them
 * @param droppedRows    history rows without a readable date or without a required field
 * @param intraday       intraday values by target field, empty for a history endpoint
 * @param timestamp      time of the last price in UTC, may be null
 * @param failure        why there is no answer or why it could not be read, otherwise null
 */
record EndpointProbe(LocalDate from, String url, String finalHost, int status, String contentType, String body,
    long durationMillis, List<Historyquote> delivered, List<Historyquote> usable, int droppedRows,
    Map<String, Double> intraday, LocalDateTime timestamp, Exception failure) {

  /** Date of the last row, after which loading a paged history goes on. */
  LocalDate lastUsableDate() {
    return usable.isEmpty() ? null : usable.getLast().getDate();
  }
}
