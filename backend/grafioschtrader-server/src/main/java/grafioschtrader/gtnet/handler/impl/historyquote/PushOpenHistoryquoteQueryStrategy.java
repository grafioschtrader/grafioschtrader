package grafioschtrader.gtnet.handler.impl.historyquote;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.GTNetHistoryquote;
import grafioschtrader.entities.GTNetInstrumentCurrencypair;
import grafioschtrader.entities.GTNetInstrumentSecurity;
import grafioschtrader.gtnet.m2m.model.HistoryquoteRecordDTO;
import grafioschtrader.gtnet.m2m.model.InstrumentHistoryquoteDTO;
import grafioschtrader.repository.GTNetHistoryquoteJpaRepository;
import grafioschtrader.repository.GTNetInstrumentCurrencypairJpaRepository;
import grafioschtrader.repository.GTNetInstrumentSecurityJpaRepository;

/**
 * Strategy for AC_PUSH_OPEN mode: queries GTNetHistoryquote (for foreign instruments) or local historyquote table (for
 * local instruments).
 *
 * Behavior:
 * <ul>
 * <li>Queries GTNetInstrumentSecurity/GTNetInstrumentCurrencypair to find instruments in the pool</li>
 * <li>Uses JOIN-based locality lookup to determine which instruments exist locally</li>
 * <li>For local instruments with the send flag: reads the local historyquote table</li>
 * <li>For all others, a private security included: reads the gt_net_historyquote table</li>
 * <li>Reads recent periods in one query and older periods per instrument, see {@link #loadRecords}</li>
 * <li>For instruments NOT found in the pool with historical data to share: creates new entries</li>
 * <li>Returns historical data for all matching instruments within the requested date range</li>
 * </ul>
 */
@Component
public class PushOpenHistoryquoteQueryStrategy extends BaseHistoryquoteQueryStrategy {

  @Autowired
  private GTNetInstrumentSecurityJpaRepository gtNetInstrumentSecurityJpaRepository;

  @Autowired
  private GTNetInstrumentCurrencypairJpaRepository gtNetInstrumentCurrencypairJpaRepository;

  @Autowired
  private GTNetHistoryquoteJpaRepository gtNetHistoryquoteJpaRepository;

  @Override
  @Transactional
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

    // Single batch query for all security instruments from pool
    List<GTNetInstrumentSecurity> instruments = gtNetInstrumentSecurityJpaRepository
        .findByIsinCurrencyTuples(tuplesAndMap.tuples());

    // Track which instruments were found in the pool
    Set<String> foundKeys = new HashSet<>();

    if (!instruments.isEmpty()) {
      Map<Integer, Integer> localIdByInstrument = findSendableLocalIds(gtNetInstrumentSecurityJpaRepository
          .findLocalSecurityMappings(
              instruments.stream().map(GTNetInstrumentSecurity::getIdGtNetInstrument).toList()),
          sendableIds);
      Map<Integer, InstrumentHistoryquoteDTO> localRequests = new HashMap<>();
      Map<Integer, InstrumentHistoryquoteDTO> poolRequests = new HashMap<>();
      for (GTNetInstrumentSecurity instrument : instruments) {
        String key = instrument.getIsin() + ":" + instrument.getCurrency();
        foundKeys.add(key);
        InstrumentHistoryquoteDTO req = tuplesAndMap.requestMap().get(key);
        if (hasPeriod(req)) {
          Integer localId = localIdByInstrument.get(instrument.getIdGtNetInstrument());
          if (localId != null) {
            localRequests.put(localId, req);
          } else {
            poolRequests.put(instrument.getIdGtNetInstrument(), req);
          }
        }
      }
      addResponses(localRequests, localQuotes(), result);
      addResponses(poolRequests, poolQuotes(), result);
    }

    // For instruments not found in pool, create entries if request has records to store
    createNewSecurityInstruments(tuplesAndMap.requestMap(), foundKeys);

    return result;
  }

  @Override
  @Transactional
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

    // Single batch query for all currency pair instruments from pool
    List<GTNetInstrumentCurrencypair> instruments = gtNetInstrumentCurrencypairJpaRepository
        .findByCurrencyTuples(tuplesAndMap.tuples());

    // Track which instruments were found in the pool
    Set<String> foundKeys = new HashSet<>();

    if (!instruments.isEmpty()) {
      Map<Integer, Integer> localIdByInstrument = findSendableLocalIds(gtNetInstrumentCurrencypairJpaRepository
          .findLocalCurrencypairMappings(
              instruments.stream().map(GTNetInstrumentCurrencypair::getIdGtNetInstrument).toList()),
          sendableIds);
      Map<Integer, InstrumentHistoryquoteDTO> localRequests = new HashMap<>();
      Map<Integer, InstrumentHistoryquoteDTO> poolRequests = new HashMap<>();
      for (GTNetInstrumentCurrencypair instrument : instruments) {
        String key = instrument.getFromCurrency() + ":" + instrument.getToCurrency();
        foundKeys.add(key);
        InstrumentHistoryquoteDTO req = tuplesAndMap.requestMap().get(key);
        if (hasPeriod(req)) {
          Integer localId = localIdByInstrument.get(instrument.getIdGtNetInstrument());
          if (localId != null) {
            localRequests.put(localId, req);
          } else {
            poolRequests.put(instrument.getIdGtNetInstrument(), req);
          }
        }
      }
      addResponses(localRequests, localQuotes(), result);
      addResponses(poolRequests, poolQuotes(), result);
    }

    // For instruments not found in pool, create entries if request has records to store
    createNewCurrencypairInstruments(tuplesAndMap.requestMap(), foundKeys);

    return result;
  }

  /**
   * Adds an answer for every instrument that has prices in its requested period.
   */
  private void addResponses(Map<Integer, InstrumentHistoryquoteDTO> requestById, QuoteSource source,
      List<InstrumentHistoryquoteDTO> result) {
    loadRecords(requestById, source).forEach((id, records) -> {
      if (!records.isEmpty()) {
        result.add(buildResponse(requestById.get(id), records));
      }
    });
  }

  /**
   * Maps pool instruments to the local instruments whose own price history may be sent. A local instrument without the
   * send flag, which every private security lacks, is missing here and answered from the pool like a foreign one.
   *
   * @param mappings    rows of pool instrument id and local instrument id
   * @param sendableIds the local instruments whose history may leave this instance
   * @return local id per pool instrument id
   */
  private Map<Integer, Integer> findSendableLocalIds(List<Object[]> mappings, Set<Integer> sendableIds) {
    Map<Integer, Integer> localIdByInstrument = new HashMap<>();
    for (Object[] mapping : mappings) {
      Integer localId = ((Number) mapping[1]).intValue();
      if (sendableIds.contains(localId)) {
        localIdByInstrument.put(((Number) mapping[0]).intValue(), localId);
      }
    }
    return localIdByInstrument;
  }

  /**
   * The prices other instances delivered into the pool, addressed by the id of the pool instrument.
   */
  private QuoteSource poolQuotes() {
    return new QuoteSource() {
      @Override
      public Map<Integer, List<HistoryquoteRecordDTO>> since(List<Integer> ids, LocalDate fromDate) {
        return gtNetHistoryquoteJpaRepository.findByInstrumentIdsAndDateGreaterThanEqual(ids, fromDate).stream()
            .collect(Collectors.groupingBy(hq -> hq.getGtNetInstrument().getIdGtNetInstrument(),
                Collectors.mapping(PushOpenHistoryquoteQueryStrategy.this::toRecord, Collectors.toList())));
      }

      @Override
      public List<HistoryquoteRecordDTO> between(Integer id, LocalDate fromDate, LocalDate toDate) {
        return gtNetHistoryquoteJpaRepository.findByInstrumentIdAndDateRange(id, fromDate, toDate).stream()
            .map(PushOpenHistoryquoteQueryStrategy.this::toRecord).toList();
      }
    };
  }

  private HistoryquoteRecordDTO toRecord(GTNetHistoryquote hq) {
    return new HistoryquoteRecordDTO(hq.getDate(), hq.getOpen(), hq.getHigh(), hq.getLow(), hq.getClose(),
        hq.getVolume());
  }

  /**
   * Creates new GTNet instrument entries for securities not found in the pool. Only creates if the request has records
   * to store.
   */
  private void createNewSecurityInstruments(Map<String, InstrumentHistoryquoteDTO> requestMap, Set<String> foundKeys) {
    for (Map.Entry<String, InstrumentHistoryquoteDTO> entry : requestMap.entrySet()) {
      if (!foundKeys.contains(entry.getKey())) {
        InstrumentHistoryquoteDTO req = entry.getValue();
        if (req.getRecords() != null && !req.getRecords().isEmpty()) {
          // Create instrument entry in the pool
          GTNetInstrumentSecurity newInstrument = gtNetInstrumentSecurityJpaRepository
              .findOrCreateInstrument(req.getIsin(), req.getCurrency());

          // Store the received historical data
          storeGtNetHistoryquotes(newInstrument.getIdGtNetInstrument(), req.getRecords());
        }
      }
    }
  }

  /**
   * Creates new GTNet instrument entries for currency pairs not found in the pool. Only creates if the request has
   * records to store.
   */
  private void createNewCurrencypairInstruments(Map<String, InstrumentHistoryquoteDTO> requestMap,
      Set<String> foundKeys) {
    for (Map.Entry<String, InstrumentHistoryquoteDTO> entry : requestMap.entrySet()) {
      if (!foundKeys.contains(entry.getKey())) {
        InstrumentHistoryquoteDTO req = entry.getValue();
        if (req.getRecords() != null && !req.getRecords().isEmpty()) {
          // Create instrument entry in the pool
          GTNetInstrumentCurrencypair newInstrument = gtNetInstrumentCurrencypairJpaRepository
              .findOrCreateInstrument(req.getCurrency(), req.getToCurrency());

          // Store the received historical data
          storeGtNetHistoryquotes(newInstrument.getIdGtNetInstrument(), req.getRecords());
        }
      }
    }
  }

  /**
   * Stores historyquotes in the GTNetHistoryquote table.
   */
  private void storeGtNetHistoryquotes(Integer idGtNetInstrument, List<HistoryquoteRecordDTO> records) {
    for (HistoryquoteRecordDTO record : records) {
      if (record.getDate() != null && record.getClose() != null) {
        // Check if entry already exists
        var existing = gtNetHistoryquoteJpaRepository.findByGtNetInstrumentIdGtNetInstrumentAndDate(idGtNetInstrument,
            record.getDate());

        if (existing.isEmpty()) {
          GTNetHistoryquote hq = new GTNetHistoryquote();
          // Need to set the instrument reference - fetch it first
          var instrument = gtNetInstrumentSecurityJpaRepository.findById(idGtNetInstrument);
          if (instrument.isEmpty()) {
            var cpInstrument = gtNetInstrumentCurrencypairJpaRepository.findById(idGtNetInstrument);
            if (cpInstrument.isPresent()) {
              hq.setGtNetInstrument(cpInstrument.get());
            }
          } else {
            hq.setGtNetInstrument(instrument.get());
          }
          hq.setDate(record.getDate());
          hq.setOpen(record.getOpen());
          hq.setHigh(record.getHigh());
          hq.setLow(record.getLow());
          hq.setClose(record.getClose());
          hq.setVolume(record.getVolume());
          gtNetHistoryquoteJpaRepository.save(hq);
        }
      }
    }
  }
}
