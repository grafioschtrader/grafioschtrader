package grafioschtrader.gtnet.handler.impl.lastprice;

import java.time.LocalDateTime;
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
import grafioschtrader.gtnet.m2m.model.InstrumentPriceDTO;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;

/**
 * Strategy for AC_OPEN mode: queries local Security/Currencypair entities and updates them if incoming prices are
 * newer.
 *
 * Behavior:
 * <ul>
 * <li>Queries local Security and Currencypair entities</li>
 * <li>If incoming request prices are newer than local, updates the local entities that receive prices via GTNet</li>
 * <li>Returns local prices that are newer than what was requested, only of instruments in sendableIds</li>
 * <li>Does NOT interact with GTNetLastprice* tables</li>
 * </ul>
 *
 * This enables bidirectional price exchange: the server both receives updates and shares its own data.
 */
@Component
public class OpenLastpriceQueryStrategy implements LastpriceQueryStrategy {

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Override
  @Transactional
  public List<InstrumentPriceDTO> querySecurities(List<InstrumentPriceDTO> requested, Set<Integer> sendableIds,
      LocalDateTime minAcceptableTimestamp) {
    List<InstrumentPriceDTO> result = new ArrayList<>();
    if (requested == null || requested.isEmpty()) {
      return result;
    }

    // Build list of valid ISIN+currency tuples
    List<String[]> tuples = new ArrayList<>();
    Map<String, InstrumentPriceDTO> requestMap = new HashMap<>();
    for (InstrumentPriceDTO req : requested) {
      if (req.getIsin() != null && req.getCurrency() != null) {
        tuples.add(new String[] { req.getIsin(), req.getCurrency() });
        requestMap.put(req.getIsin() + ":" + req.getCurrency(), req);
      }
    }

    if (tuples.isEmpty()) {
      return result;
    }

    // Single batch query for all securities
    List<Security> securities = securityJpaRepository.findByIsinCurrencyTuples(tuples);

    Set<Integer> receivableIds = securityJpaRepository.findIdsWithGtNetLastpriceRecv();

    for (Security security : securities) {
      String key = security.getIsin() + ":" + security.getCurrency();
      InstrumentPriceDTO req = requestMap.get(key);
      if (req == null) {
        continue;
      }

      if (isNewer(req.getTimestamp(), security.getSTimestamp())) {
        // The requester has the newer price. It is taken over only for an instrument that receives prices.
        if (req.isPriced() && receivableIds.contains(security.getIdSecuritycurrency())) {
          req.applyTo(security);
        }
        // There is nothing newer to return for this one
      } else if (isNewer(security.getSTimestamp(), req.getTimestamp())
          && isFreshEnough(security.getSTimestamp(), minAcceptableTimestamp)) {
        // Local is newer than request and meets freshness threshold - check if we're allowed to send
        if (sendableIds.contains(security.getIdSecuritycurrency())) {
          result.add(InstrumentPriceDTO.fromSecurity(security));
        }
      }
    }

    return result;
  }

  @Override
  @Transactional
  public List<InstrumentPriceDTO> queryCurrencypairs(List<InstrumentPriceDTO> requested, Set<Integer> sendableIds,
      LocalDateTime minAcceptableTimestamp) {
    List<InstrumentPriceDTO> result = new ArrayList<>();
    if (requested == null || requested.isEmpty()) {
      return result;
    }

    // Build list of valid fromCurrency+toCurrency tuples
    List<String[]> tuples = new ArrayList<>();
    Map<String, InstrumentPriceDTO> requestMap = new HashMap<>();
    for (InstrumentPriceDTO req : requested) {
      if (req.getCurrency() != null && req.getToCurrency() != null) {
        tuples.add(new String[] { req.getCurrency(), req.getToCurrency() });
        requestMap.put(req.getCurrency() + ":" + req.getToCurrency(), req);
      }
    }

    if (tuples.isEmpty()) {
      return result;
    }

    // Single batch query for all currency pairs
    List<Currencypair> currencypairs = currencypairJpaRepository.findByCurrencyTuples(tuples);

    Set<Integer> receivableIds = currencypairJpaRepository.findIdsWithGtNetLastpriceRecv();

    for (Currencypair currencypair : currencypairs) {
      String key = currencypair.getFromCurrency() + ":" + currencypair.getToCurrency();
      InstrumentPriceDTO req = requestMap.get(key);
      if (req == null) {
        continue;
      }

      if (isNewer(req.getTimestamp(), currencypair.getSTimestamp())) {
        // The requester has the newer price. It is taken over only for an instrument that receives prices.
        if (req.isPriced() && receivableIds.contains(currencypair.getIdSecuritycurrency())) {
          req.applyTo(currencypair);
        }
        // There is nothing newer to return for this one
      } else if (isNewer(currencypair.getSTimestamp(), req.getTimestamp())
          && isFreshEnough(currencypair.getSTimestamp(), minAcceptableTimestamp)) {
        // Local is newer than request and meets freshness threshold - check if we're allowed to send
        if (sendableIds.contains(currencypair.getIdSecuritycurrency())) {
          result.add(InstrumentPriceDTO.fromCurrencypair(currencypair));
        }
      }
    }

    return result;
  }

  private boolean isNewer(LocalDateTime candidate, LocalDateTime existing) {
    if (candidate == null) {
      return false;
    }
    if (existing == null) {
      return true;
    }
    return candidate.isAfter(existing);
  }

  /**
   * Checks if the local timestamp meets the freshness threshold.
   *
   * @param localTimestamp         the timestamp to check
   * @param minAcceptableTimestamp the minimum acceptable timestamp (null means no threshold)
   * @return true if the timestamp is fresh enough or no threshold is set
   */
  private boolean isFreshEnough(LocalDateTime localTimestamp, LocalDateTime minAcceptableTimestamp) {
    if (minAcceptableTimestamp == null || localTimestamp == null) {
      return true;
    }
    return !localTimestamp.isBefore(minAcceptableTimestamp);
  }
}
