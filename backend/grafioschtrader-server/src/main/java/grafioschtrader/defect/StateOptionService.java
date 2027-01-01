package grafioschtrader.defect;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.common.DateBusinessHelper;
import grafioschtrader.entities.BankruptSecurity;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.BankruptSecurityJpaRepository;
import grafioschtrader.repository.DividendJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository;
import grafioschtrader.repository.StockexchangeJpaRepository;

/**
 * Judges what other instances state about defective securities: another stock exchange, that there are no prices any
 * more, and another distribution frequency. Everything is judged against the present state of the security, so that the
 * same rules decide what is offered and what is accepted on saving.
 */
@Service
@Transactional(readOnly = true)
class StateOptionService {

  private final SecuritycurrencyDefectJpaRepository defects;
  private final BankruptSecurityJpaRepository bankruptSecurities;
  private final DividendJpaRepository dividends;
  private final StockexchangeJpaRepository stockexchanges;

  StateOptionService(SecuritycurrencyDefectJpaRepository defects, BankruptSecurityJpaRepository bankruptSecurities,
      DividendJpaRepository dividends, StockexchangeJpaRepository stockexchanges) {
    this.defects = defects;
    this.bankruptSecurities = bankruptSecurities;
    this.dividends = dividends;
    this.stockexchanges = stockexchanges;
  }

  /**
   * Judges the statements about some securities.
   *
   * @param defective the securities with their present defects
   * @param results   what the last search found, by security; one that started from other values offers nothing
   * @param missing   the missing security actions; one whose terms are known explains the defect and comes first
   * @param ends      the possible ends, which come before a marking as without price data
   * @return the options by security, without the securities that have none
   */
  Map<Integer, StateOptions> options(Map<Security, List<InstrumentDefect>> defective,
      Map<Integer, ConnectorProposalResult> results, Map<Integer, DefectSolution> missing,
      Map<Integer, List<EndOption>> ends) {
    List<Integer> searched = defective.keySet().stream().map(Security::getIdSecuritycurrency).filter(id -> {
      DefectSolution action = missing.get(id);
      return results.containsKey(id) && results.get(id).base() != null && (action == null || action.event() == null);
    }).toList();
    if (searched.isEmpty()) {
      return Map.of();
    }
    Map<Integer, LocalDate> lastPrices = toDates(defects.findLastConnectorHistoryDates(searched));
    Map<Integer, LocalDate> lastDividends = toDates(dividends.findLastExDates(searched));
    Set<Integer> marked = bankruptSecurities.findByIdSecuritycurrencyIn(searched).stream()
        .map(BankruptSecurity::getIdSecuritycurrency).collect(Collectors.toSet());
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    Map<Integer, StateOptions> options = new HashMap<>();
    defective.forEach((security, ofSecurity) -> {
      Integer id = security.getIdSecuritycurrency();
      if (searched.contains(id) && isUnchanged(security, results.get(id), lastPrices.get(id))) {
        StateOptions found = options(security, ofSecurity, results.get(id), lastPrices.get(id), lastDividends.get(id),
            !marked.contains(id) && !ends.containsKey(id), today);
        if (!found.isEmpty()) {
          options.put(id, found);
        }
      }
    });
    return options;
  }

  /** A newer price contradicts only a search that was made because there were no prices. */
  private static boolean isUnchanged(Security security, ConnectorProposalResult result, LocalDate lastPrice) {
    return result.base().isUnchanged(security,
        result.history() == null ? result.base().lastDeliveredPrice() : lastPrice);
  }

  boolean isMarked(Integer idSecuritycurrency) {
    return bankruptSecurities.findByIdSecuritycurrency(idSecuritycurrency).isPresent();
  }

  private StateOptions options(Security security, List<InstrumentDefect> ofSecurity, ConnectorProposalResult result,
      LocalDate lastPrice, LocalDate lastDividend, boolean markable, LocalDate today) {
    boolean history = isDefective(DefectField.ID_CONNECTOR_HISTORY, ofSecurity);
    boolean intraday = isDefective(DefectField.ID_CONNECTOR_INTRA, ofSecurity);
    boolean dividend = isDefective(DefectField.ID_CONNECTOR_DIVIDEND, ofSecurity)
        && security.isDividendCapableInstrument();
    List<NoPriceOption> noPrices = history && markable ? NoPriceEvaluation.evaluate(result, lastPrice, today)
        : List.of();
    return new StateOptions(history || intraday ? listings(security, result) : List.of(),
        // The filling needs a price to start from
        noPrices.isEmpty() || bankruptSecurities.countHistoryquotes(security.getIdSecuritycurrency()) > 0 ? noPrices
            : List.of(),
        dividend ? FrequencyEvaluation.evaluate(result, security.getDistributionFrequency(), lastDividend, today)
            : List.of());
  }

  /** An exchange that was missing at the time of the search and exists now has to be searched first. */
  private List<ListingOption> listings(Security security, ConnectorProposalResult result) {
    return ListingEvaluation.evaluate(result, security.getStockexchange().getMic()).stream()
        .filter(option -> option.problem() != ListingProblem.LISTING_UNKNOWN_EXCHANGE
            || stockexchanges.findByMic(option.mic()).isEmpty())
        .toList();
  }

  private static boolean isDefective(DefectField field, List<InstrumentDefect> ofSecurity) {
    return ofSecurity.stream().anyMatch(defect -> field.getColumn().equals(defect.field));
  }

  private static Map<Integer, LocalDate> toDates(List<Object[]> rows) {
    return rows.stream().filter(row -> Objects.nonNull(DateBusinessHelper.toLocalDate(row[1])))
        .collect(Collectors.toMap(row -> ((Number) row[0]).intValue(), row -> DateBusinessHelper.toLocalDate(row[1])));
  }
}
