package grafioschtrader.gtnet.handler.impl.historyquote;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

import grafioschtrader.entities.Historyquote;
import grafioschtrader.gtnet.m2m.model.HistoryquoteRecordDTO;
import grafioschtrader.gtnet.m2m.model.InstrumentHistoryquoteDTO;
import grafioschtrader.repository.HistoryquoteJpaRepository;

/**
 * Abstract base class providing common functionality for historyquote query strategies.
 *
 * Shared functionality includes:
 * <ul>
 * <li>Tuple building for batch queries (ISIN+currency or fromCurrency+toCurrency)</li>
 * <li>Request map creation for O(1) lookup by instrument key</li>
 * <li>Reading the requested periods, recent ones in one query and older ones per instrument</li>
 * <li>Response DTO building with instrument identification and records</li>
 * </ul>
 *
 * @see OpenHistoryquoteQueryStrategy for AC_OPEN mode implementation
 * @see PushOpenHistoryquoteQueryStrategy for AC_PUSH_OPEN mode implementation
 */
public abstract class BaseHistoryquoteQueryStrategy implements HistoryquoteQueryStrategy {

  private static final Logger log = LoggerFactory.getLogger(BaseHistoryquoteQueryStrategy.class);

  /**
   * Age in days up to which the start of a requested period may be read together with other instruments. Older periods
   * are read per instrument.
   */
  protected static final int THRESHOLD_DAYS = 10;

  /** Number of records after which no further instrument with an older period is added to an answer. */
  public static final int MAX_RECORDS_PER_ANSWER = 10_000;

  @Autowired
  protected HistoryquoteJpaRepository historyquoteJpaRepository;

  /**
   * Container for tuples and request map, used for batch processing.
   *
   * @param tuples     list of [isin, currency] or [fromCurrency, toCurrency] pairs
   * @param requestMap map from composite key (e.g., "ISIN:currency") to the original request DTO
   */
  protected record TuplesAndRequestMap(List<String[]> tuples, Map<String, InstrumentHistoryquoteDTO> requestMap) {
  }

  /**
   * Builds tuples and request map for securities (ISIN + currency).
   *
   * @param requested list of requested securities
   * @return TuplesAndRequestMap with valid tuples and key-to-request mapping
   */
  protected TuplesAndRequestMap buildSecurityTuplesAndRequestMap(List<InstrumentHistoryquoteDTO> requested) {
    List<String[]> tuples = new ArrayList<>();
    Map<String, InstrumentHistoryquoteDTO> requestMap = new HashMap<>();

    for (InstrumentHistoryquoteDTO req : requested) {
      if (req.getIsin() != null && req.getCurrency() != null) {
        tuples.add(new String[] { req.getIsin(), req.getCurrency() });
        requestMap.put(req.getIsin() + ":" + req.getCurrency(), req);
      }
    }

    return new TuplesAndRequestMap(tuples, requestMap);
  }

  /**
   * Builds tuples and request map for currency pairs (fromCurrency + toCurrency).
   *
   * @param requested list of requested currency pairs
   * @return TuplesAndRequestMap with valid tuples and key-to-request mapping
   */
  protected TuplesAndRequestMap buildCurrencypairTuplesAndRequestMap(List<InstrumentHistoryquoteDTO> requested) {
    List<String[]> tuples = new ArrayList<>();
    Map<String, InstrumentHistoryquoteDTO> requestMap = new HashMap<>();

    for (InstrumentHistoryquoteDTO req : requested) {
      if (req.getCurrency() != null && req.getToCurrency() != null) {
        tuples.add(new String[] { req.getCurrency(), req.getToCurrency() });
        requestMap.put(req.getCurrency() + ":" + req.getToCurrency(), req);
      }
    }

    return new TuplesAndRequestMap(tuples, requestMap);
  }

  /**
   * Reads the records every request asks for. Instruments whose period starts within the last {@link #THRESHOLD_DAYS}
   * days share one query from the oldest of these starts. Every other instrument is read on its own with both dates,
   * the shortest period first, because a common start would either truncate its history or load years of prices for
   * all of them.
   *
   * An answer holds about {@link #MAX_RECORDS_PER_ANSWER} records, so that it stays below the size a peer reads. The
   * instruments beyond that are left out as a whole and stay open at the requester; the period of an instrument is
   * never truncated, since the requester would not ask for the missing days again.
   *
   * @param requestById the requests, each with both dates, keyed by the id the source uses
   * @param source      the table to read from
   * @return the records per id in ascending order of date. The list is empty when there are none in the period, and the
   *         id is missing when the instrument was left out.
   */
  protected Map<Integer, List<HistoryquoteRecordDTO>> loadRecords(Map<Integer, InstrumentHistoryquoteDTO> requestById,
      QuoteSource source) {
    LocalDate thresholdDate = LocalDate.now().minusDays(THRESHOLD_DAYS);
    Map<Boolean, List<Integer>> idsByRecent = requestById.entrySet().stream()
        .sorted(Comparator.comparing(entry -> entry.getValue().getFromDate(), Comparator.reverseOrder()))
        .collect(Collectors.partitioningBy(entry -> !entry.getValue().getFromDate().isBefore(thresholdDate),
            Collectors.mapping(Map.Entry::getKey, Collectors.toList())));

    Map<Integer, List<HistoryquoteRecordDTO>> recordsById = new HashMap<>();
    int recordCount = 0;
    List<Integer> recentIds = idsByRecent.get(true);
    if (!recentIds.isEmpty()) {
      Map<Integer, List<HistoryquoteRecordDTO>> quotes = source.since(recentIds,
          requestById.get(recentIds.getLast()).getFromDate());
      for (Integer id : recentIds) {
        InstrumentHistoryquoteDTO req = requestById.get(id);
        List<HistoryquoteRecordDTO> records = filterRecordsByDateRange(quotes.getOrDefault(id, List.of()),
            req.getFromDate(), req.getToDate());
        recordsById.put(id, records);
        recordCount += records.size();
      }
    }

    boolean firstOlder = true;
    for (Integer id : idsByRecent.get(false)) {
      InstrumentHistoryquoteDTO req = requestById.get(id);
      List<HistoryquoteRecordDTO> records = source.between(id, req.getFromDate(), req.getToDate());
      if (!firstOlder && recordCount + records.size() > MAX_RECORDS_PER_ANSWER) {
        log.info("Answer is full with {} historyquotes, {} of {} instruments are left out", recordCount,
            requestById.size() - recordsById.size(), requestById.size());
        break;
      }
      recordsById.put(id, records);
      recordCount += records.size();
      firstOlder = false;
    }
    return recordsById;
  }

  /**
   * Table a strategy reads its prices from, addressed by the ids of that table.
   */
  protected interface QuoteSource {

    /** Reads all records of several instruments from a common date on, grouped by id. */
    Map<Integer, List<HistoryquoteRecordDTO>> since(List<Integer> ids, LocalDate fromDate);

    /** Reads the records of one instrument between two dates (both inclusive), in ascending order of date. */
    List<HistoryquoteRecordDTO> between(Integer id, LocalDate fromDate, LocalDate toDate);
  }

  /**
   * The price history of the instruments of this instance.
   *
   * @return source addressed by the id of the local security or currency pair
   */
  protected QuoteSource localQuotes() {
    return new QuoteSource() {
      @Override
      public Map<Integer, List<HistoryquoteRecordDTO>> since(List<Integer> ids, LocalDate fromDate) {
        return historyquoteJpaRepository.findByIdSecuritycurrencyInAndDateGreaterThanEqual(ids, fromDate).stream()
            .collect(Collectors.groupingBy(Historyquote::getIdSecuritycurrency,
                Collectors.mapping(BaseHistoryquoteQueryStrategy.this::toRecord, Collectors.toList())));
      }

      @Override
      public List<HistoryquoteRecordDTO> between(Integer id, LocalDate fromDate, LocalDate toDate) {
        return historyquoteJpaRepository.findByIdSecuritycurrencyAndDateBetweenOrderByDate(id, fromDate, toDate)
            .stream().map(BaseHistoryquoteQueryStrategy.this::toRecord).toList();
      }
    };
  }

  private HistoryquoteRecordDTO toRecord(Historyquote hq) {
    return new HistoryquoteRecordDTO(hq.getDate(), hq.getOpen(), hq.getHigh(), hq.getLow(), hq.getClose(),
        hq.getVolume());
  }

  /**
   * Builds the answer to a request, which names the instrument and the period.
   *
   * @param req     the request of the instrument
   * @param records the historyquote records within the requested period
   * @return the answer for this instrument
   */
  protected InstrumentHistoryquoteDTO buildResponse(InstrumentHistoryquoteDTO req,
      List<HistoryquoteRecordDTO> records) {
    InstrumentHistoryquoteDTO response = new InstrumentHistoryquoteDTO();
    response.setIsin(req.getIsin());
    response.setCurrency(req.getCurrency());
    response.setToCurrency(req.getToCurrency());
    response.setFromDate(req.getFromDate());
    response.setToDate(req.getToDate());
    response.setRecords(records);
    return response;
  }

  /**
   * Checks if a request names the period it asks for. Without both dates it cannot be answered.
   */
  protected boolean hasPeriod(InstrumentHistoryquoteDTO req) {
    return req != null && req.getFromDate() != null && req.getToDate() != null;
  }

  /**
   * Filters historyquote records to keep only those within the specified date range.
   *
   * @param records  list of records to filter
   * @param fromDate start date (inclusive)
   * @param toDate   end date (inclusive)
   * @return filtered list containing only records within the date range
   */
  private List<HistoryquoteRecordDTO> filterRecordsByDateRange(List<HistoryquoteRecordDTO> records,
      LocalDate fromDate, LocalDate toDate) {
    return records.stream()
        .filter(record -> !record.getDate().isBefore(fromDate) && !record.getDate().isAfter(toDate)).toList();
  }

}
