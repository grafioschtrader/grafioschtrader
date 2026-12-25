package grafioschtrader.gtnet.handler.impl.historyquote;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.m2m.model.InstrumentHistoryquoteDTO;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;

/**
 * Strategy for AC_OPEN mode: queries local Security/Currencypair historyquote data only.
 *
 * Behavior:
 * <ul>
 * <li>Queries local Security and Currencypair entities to find matching instruments</li>
 * <li>Reads recent periods in one query and older periods per instrument, see {@link #loadRecords}</li>
 * <li>Only sends data of the instruments in sendableIds; an empty set releases nothing</li>
 * <li>Returns local historical data that matches the request</li>
 * <li>For instruments where no data is available AND the server WANTS to receive data, returns a "want to receive"
 * marker with the date from which data is desired</li>
 * <li>Does NOT interact with GTNetHistoryquote table</li>
 * </ul>
 *
 * Unlike AC_PUSH_OPEN, this mode only shares data from instruments that exist in the local database, and must consider
 * sendableIds to filter what can be exchanged.
 */
@Component
public class OpenHistoryquoteQueryStrategy extends BaseHistoryquoteQueryStrategy {

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Override
  @Transactional(readOnly = true)
  public List<InstrumentHistoryquoteDTO> querySecurities(List<InstrumentHistoryquoteDTO> requested,
      Set<Integer> sendableIds) {
    List<InstrumentHistoryquoteDTO> result = new ArrayList<>();
    if (requested == null || requested.isEmpty()) {
      return result;
    }

    // Build tuples and request map using base class
    TuplesAndRequestMap tuplesAndMap = buildSecurityTuplesAndRequestMap(requested);
    if (tuplesAndMap.tuples().isEmpty()) {
      return result;
    }

    // Get IDs of securities we want to receive historical data for
    Set<Integer> receivableIds = securityJpaRepository.findIdsWithGtNetHistoricalRecv();

    // Single batch query for all securities
    List<Security> securities = securityJpaRepository.findByIsinCurrencyTuples(tuplesAndMap.tuples());

    if (securities.isEmpty()) {
      return result;
    }

    Map<Integer, InstrumentHistoryquoteDTO> requestById = new HashMap<>();
    Map<Integer, Security> securityById = new HashMap<>();
    for (Security security : securities) {
      Integer id = security.getIdSecuritycurrency();
      InstrumentHistoryquoteDTO req = tuplesAndMap.requestMap()
          .get(security.getIsin() + ":" + security.getCurrency());
      if (!sendableIds.contains(id)) {
        if (receivableIds.contains(id)) {
          // Cannot send, but want to receive - add marker
          addWantToReceiveMarkerForSecurity(result, security);
        }
      } else if (hasPeriod(req)) {
        requestById.put(id, req);
        securityById.put(id, security);
      }
    }

    loadRecords(requestById, localQuotes()).forEach((id, records) -> {
      if (!records.isEmpty()) {
        result.add(buildResponse(requestById.get(id), records));
      } else if (receivableIds.contains(id)) {
        // No quotes available in requested range but we want to receive data
        addWantToReceiveMarkerForSecurity(result, securityById.get(id));
      }
    });

    return result;
  }

  /**
   * Adds a "want to receive" marker for a security. The marker indicates the date from which we need historical data.
   */
  private void addWantToReceiveMarkerForSecurity(List<InstrumentHistoryquoteDTO> result, Security security) {
    LocalDate latestDate = historyquoteJpaRepository.getMaxDateByIdSecurity(security.getIdSecuritycurrency());
    if (latestDate != null) {
      LocalDate wantsFromDate = latestDate.plusDays(1);
      result.add(InstrumentHistoryquoteDTO.forSecurityWantToReceive(security.getIsin(), security.getCurrency(),
          wantsFromDate));
    } else {
      // No local data at all - want data from the security's active date
      LocalDate activeFrom = security.getActiveFromDate();
      if (activeFrom != null) {
        result.add(
            InstrumentHistoryquoteDTO.forSecurityWantToReceive(security.getIsin(), security.getCurrency(), activeFrom));
      }
    }
  }

  @Override
  @Transactional(readOnly = true)
  public List<InstrumentHistoryquoteDTO> queryCurrencypairs(List<InstrumentHistoryquoteDTO> requested,
      Set<Integer> sendableIds) {
    List<InstrumentHistoryquoteDTO> result = new ArrayList<>();
    if (requested == null || requested.isEmpty()) {
      return result;
    }

    // Build tuples and request map using base class
    TuplesAndRequestMap tuplesAndMap = buildCurrencypairTuplesAndRequestMap(requested);
    if (tuplesAndMap.tuples().isEmpty()) {
      return result;
    }

    // Get IDs of currency pairs we want to receive historical data for
    Set<Integer> receivableIds = currencypairJpaRepository.findIdsWithGtNetHistoricalRecv();

    // Single batch query for all currency pairs
    List<Currencypair> currencypairs = currencypairJpaRepository.findByCurrencyTuples(tuplesAndMap.tuples());

    if (currencypairs.isEmpty()) {
      return result;
    }

    Map<Integer, InstrumentHistoryquoteDTO> requestById = new HashMap<>();
    Map<Integer, Currencypair> pairById = new HashMap<>();
    for (Currencypair pair : currencypairs) {
      Integer id = pair.getIdSecuritycurrency();
      InstrumentHistoryquoteDTO req = tuplesAndMap.requestMap()
          .get(pair.getFromCurrency() + ":" + pair.getToCurrency());
      if (!sendableIds.contains(id)) {
        if (receivableIds.contains(id)) {
          // Cannot send, but want to receive - add marker
          addWantToReceiveMarkerForCurrencypair(result, pair);
        }
      } else if (hasPeriod(req)) {
        requestById.put(id, req);
        pairById.put(id, pair);
      }
    }

    loadRecords(requestById, localQuotes()).forEach((id, records) -> {
      if (!records.isEmpty()) {
        result.add(buildResponse(requestById.get(id), records));
      } else if (receivableIds.contains(id)) {
        // No quotes available in requested range but we want to receive data
        addWantToReceiveMarkerForCurrencypair(result, pairById.get(id));
      }
    });

    return result;
  }

  /**
   * Adds a "want to receive" marker for a currency pair. The marker indicates the date from which we need historical
   * data.
   */
  private void addWantToReceiveMarkerForCurrencypair(List<InstrumentHistoryquoteDTO> result,
      Currencypair currencypair) {
    LocalDate latestDate = historyquoteJpaRepository.getMaxDateByIdSecurity(currencypair.getIdSecuritycurrency());
    if (latestDate != null) {
      LocalDate wantsFromDate = latestDate.plusDays(1);
      result.add(InstrumentHistoryquoteDTO.forCurrencypairWantToReceive(currencypair.getFromCurrency(),
          currencypair.getToCurrency(), wantsFromDate));
    }
    // Note: Currency pairs don't have an activeFromDate like securities
  }

}
