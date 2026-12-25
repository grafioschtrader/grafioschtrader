package grafioschtrader.service;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.m2m.model.InstrumentPriceDTO;
import grafioschtrader.gtnet.model.msg.LastpriceExchangeMsg;

/**
 * Tracks instruments during GTNet price exchange, maintaining state of which have been filled with prices.
 *
 * This helper class manages the intersection of watchlist instruments with GTNet-enabled instruments and tracks which
 * ones have received price updates from remote servers. It supports:
 * <ul>
 * <li>Building the initial set from securities and currency pairs</li>
 * <li>Creating request DTOs with current timestamps</li>
 * <li>Marking instruments as filled when prices are received</li>
 * <li>Returning unfilled instruments for fallback to connectors</li>
 * </ul>
 */
public class InstrumentExchangeSet {

  private final Map<String, Security> securities = new HashMap<>();
  private final Map<String, Currencypair> currencypairs = new HashMap<>();
  private final Set<String> filledKeys = new HashSet<>();

  /**
   * Adds a security to the exchange set.
   *
   * @param security the security to add
   * @return true if the security was added; false if it has no ISIN and therefore cannot take part in the exchange. The
   *         caller must hand such a security to the connector, otherwise nobody loads it.
   */
  public boolean addSecurity(Security security) {
    if (security.getIsin() == null) {
      return false;
    }
    securities.put(buildSecurityKey(security.getIsin(), security.getCurrency()), security);
    return true;
  }

  /**
   * Adds a currency pair to the exchange set.
   *
   * @param currencypair the currency pair to add
   */
  public void addCurrencypair(Currencypair currencypair) {
    String key = buildCurrencypairKey(currencypair.getFromCurrency(), currencypair.getToCurrency());
    currencypairs.put(key, currencypair);
  }

  /**
   * Marks an instrument as filled with price data.
   *
   * @param key the instrument key (ISIN:currency or from:to)
   */
  public void markAsFilled(String key) {
    filledKeys.add(key);
  }

  /**
   * Processes a response from a remote server, updating local entities and marking as filled. Only what this server was
   * asked for counts: a price of any other instrument, a price without time and a price older than the requested
   * minimum leave the instrument open for the next supplier or the connector.
   *
   * @param request  the request the server answered, with the oldest acceptable price time, which may be null
   * @param response the received prices
   * @return the number of entities that were successfully updated with newer data
   */
  public int processResponse(LastpriceExchangeMsg request, LastpriceExchangeMsg response) {
    int updatedCount = 0;
    for (InstrumentPriceDTO dto : usablePrices(request.securities, response.securities,
        request.minAcceptableTimestamp)) {
      Security security = securities.get(dto.getKey());
      if (security != null && isNewer(dto.getTimestamp(), security.getSTimestamp())) {
        dto.applyTo(security);
        markAsFilled(dto.getKey());
        updatedCount++;
      }
    }
    for (InstrumentPriceDTO dto : usablePrices(request.currencypairs, response.currencypairs,
        request.minAcceptableTimestamp)) {
      Currencypair currencypair = currencypairs.get(dto.getKey());
      if (currencypair != null && isNewer(dto.getTimestamp(), currencypair.getSTimestamp())) {
        dto.applyTo(currencypair);
        markAsFilled(dto.getKey());
        updatedCount++;
      }
    }
    return updatedCount;
  }

  private static List<InstrumentPriceDTO> usablePrices(List<InstrumentPriceDTO> requested,
      List<InstrumentPriceDTO> answered, LocalDateTime minAcceptableTimestamp) {
    if (requested == null || answered == null) {
      return List.of();
    }
    // Times travel with a precision of seconds
    LocalDateTime oldest = minAcceptableTimestamp == null ? null
        : minAcceptableTimestamp.truncatedTo(ChronoUnit.SECONDS);
    Set<String> requestedKeys = requested.stream().map(InstrumentPriceDTO::getKey).collect(Collectors.toSet());
    return answered.stream().filter(dto -> dto.isPriced() && requestedKeys.contains(dto.getKey())
        && (oldest == null || !dto.getTimestamp().isBefore(oldest))).toList();
  }

  /**
   * Creates request DTOs for unfilled securities with current timestamps.
   *
   * @return list of InstrumentPriceDTO for securities that haven't been filled
   */
  public List<InstrumentPriceDTO> getUnfilledSecurityDTOs() {
    List<InstrumentPriceDTO> result = new ArrayList<>();
    for (Map.Entry<String, Security> entry : securities.entrySet()) {
      if (!filledKeys.contains(entry.getKey())) {
        result.add(requestFor(entry.getValue()));
      }
    }
    return result;
  }

  /**
   * Creates request DTOs for unfilled currency pairs with current timestamps.
   *
   * @return list of InstrumentPriceDTO for currency pairs that haven't been filled
   */
  public List<InstrumentPriceDTO> getUnfilledCurrencypairDTOs() {
    List<InstrumentPriceDTO> result = new ArrayList<>();
    for (Map.Entry<String, Currencypair> entry : currencypairs.entrySet()) {
      if (!filledKeys.contains(entry.getKey())) {
        result.add(requestFor(entry.getValue()));
      }
    }
    return result;
  }

  /**
   * Returns securities that haven't been filled (for fallback to connectors).
   *
   * @return list of unfilled Security entities
   */
  public List<Security> getUnfilledSecurities() {
    List<Security> result = new ArrayList<>();
    for (Map.Entry<String, Security> entry : securities.entrySet()) {
      if (!filledKeys.contains(entry.getKey())) {
        result.add(entry.getValue());
      }
    }
    return result;
  }

  /**
   * Returns currency pairs that haven't been filled (for fallback to connectors).
   *
   * @return list of unfilled Currencypair entities
   */
  public List<Currencypair> getUnfilledCurrencypairs() {
    List<Currencypair> result = new ArrayList<>();
    for (Map.Entry<String, Currencypair> entry : currencypairs.entrySet()) {
      if (!filledKeys.contains(entry.getKey())) {
        result.add(entry.getValue());
      }
    }
    return result;
  }

  /**
   * Returns securities that GTNet successfully filled with fresh price data.
   *
   * @return list of filled Security entities
   */
  public List<Security> getFilledSecurities() {
    List<Security> result = new ArrayList<>();
    for (Map.Entry<String, Security> entry : securities.entrySet()) {
      if (filledKeys.contains(entry.getKey())) {
        result.add(entry.getValue());
      }
    }
    return result;
  }

  /**
   * Returns currency pairs that GTNet successfully filled with fresh price data.
   *
   * @return list of filled Currencypair entities
   */
  public List<Currencypair> getFilledCurrencypairs() {
    List<Currencypair> result = new ArrayList<>();
    for (Map.Entry<String, Currencypair> entry : currencypairs.entrySet()) {
      if (filledKeys.contains(entry.getKey())) {
        result.add(entry.getValue());
      }
    }
    return result;
  }

  /**
   * Returns all securities (both filled and unfilled).
   *
   * @return list of all Security entities in this set
   */
  public List<Security> getAllSecurities() {
    return new ArrayList<>(securities.values());
  }

  /**
   * Returns all currency pairs (both filled and unfilled).
   *
   * @return list of all Currencypair entities in this set
   */
  public List<Currencypair> getAllCurrencypairs() {
    return new ArrayList<>(currencypairs.values());
  }

  /**
   * Checks if all instruments have been filled.
   *
   * @return true if no unfilled instruments remain
   */
  public boolean allFilled() {
    return filledKeys.size() >= (securities.size() + currencypairs.size());
  }

  /**
   * Returns the count of unfilled instruments.
   *
   * @return number of instruments still needing prices
   */
  public int getUnfilledCount() {
    return (securities.size() + currencypairs.size()) - filledKeys.size();
  }

  /**
   * Returns the total count of instruments in this set.
   *
   * @return total number of securities + currency pairs
   */
  public int getTotalCount() {
    return securities.size() + currencypairs.size();
  }

  /**
   * Checks if this set is empty.
   *
   * @return true if no instruments have been added
   */
  public boolean isEmpty() {
    return securities.isEmpty() && currencypairs.isEmpty();
  }

  /**
   * Returns all instrument IDs in this set. Used for batch loading GNetSupplierDetail entries.
   *
   * @return list of all securitycurrency IDs in this set
   */
  public List<Integer> getAllInstrumentIds() {
    List<Integer> ids = new ArrayList<>();
    for (Security s : securities.values()) {
      ids.add(s.getIdSecuritycurrency());
    }
    for (Currencypair cp : currencypairs.values()) {
      ids.add(cp.getIdSecuritycurrency());
    }
    return ids;
  }

  /**
   * Creates request DTOs for unfilled securities, filtered to only include instruments in the allowed set. Used when
   * querying AC_OPEN suppliers that only support specific instruments.
   *
   * @param allowedIds set of instrument IDs to include in the result
   * @return list of InstrumentPriceDTO for unfilled securities that are in the allowed set
   */
  public List<InstrumentPriceDTO> getUnfilledSecurityDTOsFiltered(Set<Integer> allowedIds) {
    List<InstrumentPriceDTO> result = new ArrayList<>();
    for (Map.Entry<String, Security> entry : securities.entrySet()) {
      if (!filledKeys.contains(entry.getKey()) && allowedIds.contains(entry.getValue().getIdSecuritycurrency())) {
        result.add(requestFor(entry.getValue()));
      }
    }
    return result;
  }

  /**
   * Creates request DTOs for unfilled currency pairs, filtered to only include instruments in the allowed set. Used
   * when querying AC_OPEN suppliers that only support specific instruments.
   *
   * @param allowedIds set of instrument IDs to include in the result
   * @return list of InstrumentPriceDTO for unfilled currency pairs that are in the allowed set
   */
  public List<InstrumentPriceDTO> getUnfilledCurrencypairDTOsFiltered(Set<Integer> allowedIds) {
    List<InstrumentPriceDTO> result = new ArrayList<>();
    for (Map.Entry<String, Currencypair> entry : currencypairs.entrySet()) {
      if (!filledKeys.contains(entry.getKey()) && allowedIds.contains(entry.getValue().getIdSecuritycurrency())) {
        result.add(requestFor(entry.getValue()));
      }
    }
    return result;
  }

  // Helper methods

  private static String buildSecurityKey(String isin, String currency) {
    return isin + ":" + currency;
  }

  private static String buildCurrencypairKey(String fromCurrency, String toCurrency) {
    return fromCurrency + ":" + toCurrency;
  }

  private static boolean isNewer(LocalDateTime incoming, LocalDateTime existing) {
    if (existing == null) {
      return incoming != null;
    }
    if (incoming == null) {
      return false;
    }
    return incoming.isAfter(existing);
  }

  /**
   * Names a security in a request. The local price travels along only if it may leave this instance, because the peer
   * stores it.
   */
  private static InstrumentPriceDTO requestFor(Security security) {
    return PushOpenServerContext.isLastpriceSendable(security) ? InstrumentPriceDTO.fromSecurity(security)
        : InstrumentPriceDTO.forKey(security.getIsin(), security.getCurrency(), null);
  }

  /** Names a currency pair in a request, see {@link #requestFor(Security)}. */
  private static InstrumentPriceDTO requestFor(Currencypair currencypair) {
    return currencypair.isGtNetLastpriceSend() ? InstrumentPriceDTO.fromCurrencypair(currencypair)
        : InstrumentPriceDTO.forKey(null, currencypair.getFromCurrency(), currencypair.getToCurrency());
  }
}
