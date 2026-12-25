package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import grafiosch.entities.GNet;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.gtnet.m2m.model.HistoryquoteRecordDTO;
import grafioschtrader.gtnet.m2m.model.InstrumentHistoryquoteDTO;
import grafioschtrader.gtnet.model.msg.HistoryquoteExchangeMsg;
import grafioschtrader.priceupdate.historyquote.SecurityCurrencyMaxHistoryquoteData;

/**
 * Tracks instruments during GTNet historyquote exchange, maintaining state of which have been filled.
 *
 * This helper class manages the intersection of BaseHistoryquoteThru instruments with GTNet-enabled instruments and
 * tracks which ones have received historical quotes from remote servers. It supports:
 * <ul>
 * <li>Building the initial set from SecurityCurrencyMaxHistoryquoteData</li>
 * <li>Creating request DTOs with date ranges</li>
 * <li>Marking instruments as filled when historyquotes are received</li>
 * <li>Tracking "want to receive" markers from suppliers for push-back</li>
 * <li>Returning unfilled instruments for fallback to connectors</li>
 * </ul>
 *
 * @param <S> Security or Currencypair
 */
public class HistoryquoteExchangeSet<S extends Securitycurrency<S>> {

  private static final Logger log = LoggerFactory.getLogger(HistoryquoteExchangeSet.class);

  private final Map<String, SecurityCurrencyMaxHistoryquoteData<S>> instruments = new HashMap<>();
  private final Map<String, LocalDate> fromDates = new HashMap<>();
  private final Map<String, LocalDate> toDates = new HashMap<>();
  private final Set<String> filledKeys = new HashSet<>();
  private final Map<GNet, List<InstrumentHistoryquoteDTO>> wantToReceiveBySupplier = new HashMap<>();
  private final Map<String, InstrumentHistoryquoteDTO> receivedData = new HashMap<>();

  /**
   * Adds an instrument to the exchange set with its date range.
   *
   * @param data     the SecurityCurrencyMaxHistoryquoteData from BaseHistoryquoteThru
   * @param fromDate the start date for historyquote request
   * @param toDate   the end date for historyquote request
   * @return true if the instrument was added; false if it has no exchange key (a security without ISIN) and therefore
   *         cannot take part in the exchange. The caller must hand such an instrument to the connector, otherwise
   *         nobody loads it.
   */
  public boolean addInstrument(SecurityCurrencyMaxHistoryquoteData<S> data, LocalDate fromDate, LocalDate toDate) {
    String key = buildKey(data.getSecurityCurrency());
    if (key == null) {
      return false;
    }
    instruments.put(key, data);
    fromDates.put(key, fromDate);
    toDates.put(key, toDate);
    return true;
  }

  /**
   * Builds the instrument key based on type.
   */
  private String buildKey(S securitycurrency) {
    if (securitycurrency instanceof Security security) {
      if (security.getIsin() != null) {
        return security.getIsin() + ":" + security.getCurrency();
      }
    } else if (securitycurrency instanceof Currencypair pair) {
      return pair.getFromCurrency() + ":" + pair.getToCurrency();
    }
    return null;
  }

  /**
   * Marks an instrument as filled with historical data.
   */
  public void markAsFilled(String key) {
    filledKeys.add(key);
  }

  /**
   * Processes a response from a remote server and tracks "want to receive" markers. Only what this supplier was asked
   * for counts: any other instrument, and any date outside the requested period, is dropped.
   *
   * @param request  the request this supplier answered
   * @param response the response containing historical quotes and/or want-to-receive markers
   * @param supplier the GTNet supplier that sent this response
   * @return the number of instruments that were marked as filled
   */
  public int processResponse(HistoryquoteExchangeMsg request, HistoryquoteExchangeMsg response, GNet supplier) {
    if (response == null) {
      return 0;
    }
    Map<String, InstrumentHistoryquoteDTO> requestedSecurities = byKey(request.securities);
    Map<String, InstrumentHistoryquoteDTO> requestedPairs = byKey(request.currencypairs);

    int filledCount = fillFrom(response.getSecuritiesWithData(), requestedSecurities, supplier)
        + fillFrom(response.getCurrencypairsWithData(), requestedPairs, supplier);

    List<InstrumentHistoryquoteDTO> wantToReceive = new ArrayList<>();
    response.getSecuritiesWantingData().stream().filter(dto -> requestedSecurities.containsKey(dto.getKey()))
        .forEach(wantToReceive::add);
    response.getCurrencypairsWantingData().stream().filter(dto -> requestedPairs.containsKey(dto.getKey()))
        .forEach(wantToReceive::add);
    if (!wantToReceive.isEmpty()) {
      wantToReceiveBySupplier.put(supplier, wantToReceive);
    }

    return filledCount;
  }

  private Map<String, InstrumentHistoryquoteDTO> byKey(List<InstrumentHistoryquoteDTO> dtos) {
    Map<String, InstrumentHistoryquoteDTO> result = new HashMap<>();
    if (dtos != null) {
      dtos.forEach(dto -> result.put(dto.getKey(), dto));
    }
    return result;
  }

  /**
   * Fills the requested instruments from the answered ones.
   *
   * @return the number of instruments that received at least one requested date
   */
  private int fillFrom(List<InstrumentHistoryquoteDTO> answered, Map<String, InstrumentHistoryquoteDTO> requested,
      GNet supplier) {
    int filledCount = 0;
    for (InstrumentHistoryquoteDTO dto : answered) {
      String key = dto.getKey();
      InstrumentHistoryquoteDTO asked = requested.get(key);
      if (asked == null) {
        log.warn("Ignoring historyquotes of {} from {}, it was not requested", key, supplier.getDomainRemoteName());
        continue;
      }
      List<HistoryquoteRecordDTO> usable = dto.recordsWithin(asked.getFromDate(), asked.getToDate());
      if (usable.size() < dto.getRecordCount()) {
        log.warn("Ignoring {} of {} historyquotes of {} from {}, they are incomplete, repeated or outside {} to {}",
            dto.getRecordCount() - usable.size(), dto.getRecordCount(), key, supplier.getDomainRemoteName(),
            asked.getFromDate(), asked.getToDate());
      }
      if (!usable.isEmpty() && !filledKeys.contains(key)) {
        dto.setRecords(usable);
        markAsFilled(key);
        receivedData.put(key, dto);
        filledCount++;
      }
    }
    return filledCount;
  }

  /**
   * Creates request DTOs for unfilled securities with their date ranges.
   */
  public List<InstrumentHistoryquoteDTO> getUnfilledSecurityDTOs() {
    List<InstrumentHistoryquoteDTO> result = new ArrayList<>();
    for (Map.Entry<String, SecurityCurrencyMaxHistoryquoteData<S>> entry : instruments.entrySet()) {
      String key = entry.getKey();
      if (!filledKeys.contains(key)) {
        S sc = entry.getValue().getSecurityCurrency();
        if (sc instanceof Security security) {
          result.add(InstrumentHistoryquoteDTO.forSecurityRequest(security.getIsin(), security.getCurrency(),
              fromDates.get(key), toDates.get(key)));
        }
      }
    }
    return result;
  }

  /**
   * Creates request DTOs for unfilled currency pairs with their date ranges.
   */
  public List<InstrumentHistoryquoteDTO> getUnfilledCurrencypairDTOs() {
    List<InstrumentHistoryquoteDTO> result = new ArrayList<>();
    for (Map.Entry<String, SecurityCurrencyMaxHistoryquoteData<S>> entry : instruments.entrySet()) {
      String key = entry.getKey();
      if (!filledKeys.contains(key)) {
        S sc = entry.getValue().getSecurityCurrency();
        if (sc instanceof Currencypair pair) {
          result.add(InstrumentHistoryquoteDTO.forCurrencypairRequest(pair.getFromCurrency(), pair.getToCurrency(),
              fromDates.get(key), toDates.get(key)));
        }
      }
    }
    return result;
  }

  /**
   * Returns unfilled instruments for fallback to connectors.
   */
  public List<SecurityCurrencyMaxHistoryquoteData<S>> getUnfilledInstruments() {
    List<SecurityCurrencyMaxHistoryquoteData<S>> result = new ArrayList<>();
    for (Map.Entry<String, SecurityCurrencyMaxHistoryquoteData<S>> entry : instruments.entrySet()) {
      if (!filledKeys.contains(entry.getKey())) {
        result.add(entry.getValue());
      }
    }
    return result;
  }

  /**
   * Returns filled instruments.
   */
  public List<SecurityCurrencyMaxHistoryquoteData<S>> getFilledInstruments() {
    List<SecurityCurrencyMaxHistoryquoteData<S>> result = new ArrayList<>();
    for (Map.Entry<String, SecurityCurrencyMaxHistoryquoteData<S>> entry : instruments.entrySet()) {
      if (filledKeys.contains(entry.getKey())) {
        result.add(entry.getValue());
      }
    }
    return result;
  }

  /**
   * Returns the "want to receive" map for push-back to interested suppliers.
   */
  public Map<GNet, List<InstrumentHistoryquoteDTO>> getWantToReceiveMap() {
    return new HashMap<>(wantToReceiveBySupplier);
  }

  /**
   * Checks if all instruments have been filled.
   */
  public boolean allFilled() {
    return filledKeys.size() >= instruments.size();
  }

  /**
   * Checks if this set is empty.
   */
  public boolean isEmpty() {
    return instruments.isEmpty();
  }

  /**
   * Returns the total count of instruments in this set.
   */
  public int getTotalCount() {
    return instruments.size();
  }

  /**
   * Returns the count of unfilled instruments.
   */
  public int getUnfilledCount() {
    return instruments.size() - filledKeys.size();
  }

  /**
   * Returns the received historyquote DTO for a specific instrument.
   *
   * @param securitycurrency the security or currency pair
   * @return the received DTO with historyquote records, or null if not received
   */
  public InstrumentHistoryquoteDTO getReceivedData(S securitycurrency) {
    String key = buildKey(securitycurrency);
    return key != null ? receivedData.get(key) : null;
  }

  /**
   * Returns all received historyquote data keyed by instrument identifier. Key format: "ISIN:Currency" for securities,
   * "FromCurrency:ToCurrency" for pairs.
   */
  public Map<String, InstrumentHistoryquoteDTO> getAllReceivedData() {
    return new HashMap<>(receivedData);
  }

  /**
   * Returns all instrument IDs in this set. Used for batch loading GNetSupplierDetail entries.
   *
   * @return list of all securitycurrency IDs in this set
   */
  public List<Integer> getAllInstrumentIds() {
    List<Integer> ids = new ArrayList<>();
    for (SecurityCurrencyMaxHistoryquoteData<S> data : instruments.values()) {
      ids.add(data.getSecurityCurrency().getIdSecuritycurrency());
    }
    return ids;
  }

  /**
   * Creates request DTOs for unfilled securities, filtered to only include instruments in the allowed set. Used when
   * querying AC_OPEN suppliers that only support specific instruments.
   *
   * @param allowedIds set of instrument IDs to include in the result
   * @return list of InstrumentHistoryquoteDTO for unfilled securities that are in the allowed set
   */
  public List<InstrumentHistoryquoteDTO> getUnfilledSecurityDTOsFiltered(Set<Integer> allowedIds) {
    List<InstrumentHistoryquoteDTO> result = new ArrayList<>();
    for (Map.Entry<String, SecurityCurrencyMaxHistoryquoteData<S>> entry : instruments.entrySet()) {
      String key = entry.getKey();
      if (!filledKeys.contains(key)) {
        S sc = entry.getValue().getSecurityCurrency();
        if (sc instanceof Security security && allowedIds.contains(security.getIdSecuritycurrency())) {
          result.add(InstrumentHistoryquoteDTO.forSecurityRequest(security.getIsin(), security.getCurrency(),
              fromDates.get(key), toDates.get(key)));
        }
      }
    }
    return result;
  }

  /**
   * Creates request DTOs for unfilled currency pairs, filtered to only include instruments in the allowed set. Used
   * when querying AC_OPEN suppliers that only support specific instruments.
   *
   * @param allowedIds set of instrument IDs to include in the result
   * @return list of InstrumentHistoryquoteDTO for unfilled currency pairs that are in the allowed set
   */
  public List<InstrumentHistoryquoteDTO> getUnfilledCurrencypairDTOsFiltered(Set<Integer> allowedIds) {
    List<InstrumentHistoryquoteDTO> result = new ArrayList<>();
    for (Map.Entry<String, SecurityCurrencyMaxHistoryquoteData<S>> entry : instruments.entrySet()) {
      String key = entry.getKey();
      if (!filledKeys.contains(key)) {
        S sc = entry.getValue().getSecurityCurrency();
        if (sc instanceof Currencypair pair && allowedIds.contains(pair.getIdSecuritycurrency())) {
          result.add(InstrumentHistoryquoteDTO.forCurrencypairRequest(pair.getFromCurrency(), pair.getToCurrency(),
              fromDates.get(key), toDates.get(key)));
        }
      }
    }
    return result;
  }
}
