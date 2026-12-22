package grafioschtrader.service;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.dto.ActiveToExtension;
import grafioschtrader.dto.ActiveToExtensionRequest;
import grafioschtrader.dto.ActiveToExtensionResult;
import grafioschtrader.dto.IOutsideActiveRangeDetail;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.TransactionType;

/**
 * Moves the active until date of a security to its last transaction and adds the prices of the days in between. This
 * resolves the common case of a bond held as a direct investment: the price data ends on the last traded day, the
 * redemption and the last coupon are booked one or two days later, and those days have no price.
 *
 * <p>
 * Only trading days of the stock exchange after the last existing price and after the current end are filled, all with
 * the same close. A gap before the current end is a regular missing price and stays visible in the calendar of missing
 * prices. The daily total value of the clients picks the new prices up by itself, because it scans the creation time of
 * the prices.
 * </p>
 */
@Service
public class SecurityActiveToExtensionService {

  /** Proposed close for a bond without a sale after its end, its usual redemption price. */
  static final double BOND_REDEMPTION_CLOSE = 100.0;

  private final SecurityJpaRepository securityJpaRepository;
  private final HistoryquoteJpaRepository historyquoteJpaRepository;

  public SecurityActiveToExtensionService(SecurityJpaRepository securityJpaRepository,
      HistoryquoteJpaRepository historyquoteJpaRepository) {
    this.securityJpaRepository = securityJpaRepository;
    this.historyquoteJpaRepository = historyquoteJpaRepository;
  }

  /**
   * Proposes the new active until date and the close of the added prices from the transactions after the end.
   *
   * @param idSecuritycurrency the security
   * @param today              the client's today
   * @return the proposal
   * @throws DataViolationException when the security cannot be extended or has no transaction after its end
   */
  public ActiveToExtension getProposal(Integer idSecuritycurrency, LocalDate today) {
    Security security = getExtendableSecurity(idSecuritycurrency);
    List<IOutsideActiveRangeDetail> afterEnd = securityJpaRepository
        .getOutsideActiveRangeDetail(idSecuritycurrency, today).stream().filter(row -> "T".equals(row.getRowKind()))
        .filter(row -> row.getRowTime().toLocalDate().isAfter(security.getActiveToDate())).toList();
    if (afterEnd.isEmpty()) {
      throw new DataViolationException("active.to.date", "gt.active.to.extension.no.after.end", null);
    }
    LocalDate activeToDate = afterEnd.stream().map(row -> row.getRowTime().toLocalDate()).max(Comparator.naturalOrder())
        .orElseThrow();
    Double close = afterEnd.stream()
        .filter(row -> row.getQuotation() != null && row.getTransactionType() != null
            && row.getTransactionType().byteValue() == TransactionType.REDUCE.getValue())
        .max(Comparator.comparing(IOutsideActiveRangeDetail::getRowTime)).map(IOutsideActiveRangeDetail::getQuotation)
        .orElseGet(() -> getCloseWithoutSale(security));
    return new ActiveToExtension(security.getActiveToDate(), activeToDate, close);
  }

  /**
   * Moves the active until date and adds a price with the requested close for every trading day of the stock exchange
   * after the last existing price and after the current end, up to the new date.
   *
   * @param idSecuritycurrency the security
   * @param request            the new active until date and the close
   * @param today              the client's today; the new date may not lie after it
   * @return the number of added prices
   * @throws DataViolationException when the security cannot be extended or the date is out of bounds
   */
  @Transactional
  public ActiveToExtensionResult extend(Integer idSecuritycurrency, ActiveToExtensionRequest request, LocalDate today) {
    Security security = getExtendableSecurity(idSecuritycurrency);
    LocalDate currentActiveTo = security.getActiveToDate();
    if (request.activeToDate.isBefore(currentActiveTo)) {
      throw new DataViolationException("active.to.date", "gt.active.to.extension.before.current",
          new Object[] { currentActiveTo });
    }
    if (request.activeToDate.isAfter(today)) {
      throw new DataViolationException("active.to.date", "gt.active.to.extension.after.today", null);
    }
    LocalDate lastQuoteDate = historyquoteJpaRepository.getMaxDateByIdSecurity(idSecuritycurrency);
    LocalDate fillAfter = lastQuoteDate != null && lastQuoteDate.isAfter(currentActiveTo) ? lastQuoteDate
        : currentActiveTo;

    security.setActiveToDate(request.activeToDate);
    securityJpaRepository.saveAndFlush(security);

    List<Historyquote> addedQuotes = historyquoteJpaRepository
        .getClosedAndMissingHistoryquoteByIdSecurity(idSecuritycurrency, request.activeToDate).stream()
        .filter(row -> row.getClose() == null && row.getDate().isAfter(fillAfter))
        .map(row -> new Historyquote(idSecuritycurrency, HistoryquoteCreateType.ADD_MODIFIED_USER, row.getDate(),
            request.close))
        .toList();
    historyquoteJpaRepository.saveAll(addedQuotes);
    return new ActiveToExtensionResult(addedQuotes.size());
  }

  private Double getCloseWithoutSale(Security security) {
    if (security.getAssetClass() != null && security.getAssetClass().getCategoryType() == AssetclassType.FIXED_INCOME) {
      return BOND_REDEMPTION_CLOSE;
    }
    return historyquoteJpaRepository
        .findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc(security.getIdSecuritycurrency(),
            security.getActiveToDate())
        .map(Historyquote::getClose).orElse(null);
  }

  /**
   * A security without a market value has no prices, and the prices of a derived instrument are calculated, so neither
   * can be filled with a fixed close.
   */
  private Security getExtendableSecurity(Integer idSecuritycurrency) {
    Security security = securityJpaRepository.findById(idSecuritycurrency).orElse(null);
    if (security == null || security.isDerivedInstrument()
        || (security.getStockexchange() != null && security.getStockexchange().isNoMarketValue())) {
      throw new DataViolationException("active.to.date", "gt.active.to.extension.not.possible", null);
    }
    return security;
  }
}
