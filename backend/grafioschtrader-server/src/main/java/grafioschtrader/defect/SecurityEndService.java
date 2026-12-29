package grafioschtrader.defect;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.common.DateBusinessHelper;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.SecurityActionSupport;

/**
 * Decides whether and on which day a security can end after an event that finished its trading. The end is only ever
 * suggested: an administrator saves it in the edit dialog.
 */
@Service
public class SecurityEndService {

  private final SecurityActionSupport securityActionSupport;
  private final SecuritycurrencyDefectJpaRepository securitycurrencyDefectJpaRepository;
  private final TransactionJpaRepository transactionJpaRepository;

  public SecurityEndService(SecurityActionSupport securityActionSupport,
      SecuritycurrencyDefectJpaRepository securitycurrencyDefectJpaRepository,
      TransactionJpaRepository transactionJpaRepository) {
    this.securityActionSupport = securityActionSupport;
    this.securitycurrencyDefectJpaRepository = securitycurrencyDefectJpaRepository;
    this.transactionJpaRepository = transactionJpaRepository;
  }

  /**
   * Whether a tenant holds the security at the end of the day or still receives it from an earlier security action.
   *
   * @param idSecuritycurrency the security
   * @param today              the current day in UTC
   * @return true when the security must stay active
   */
  public boolean isNeeded(Integer idSecuritycurrency, LocalDate today) {
    return securityActionSupport.isNeeded(idSecuritycurrency, today);
  }

  /**
   * The end date of a security after an event: the day of the event, unless the security began, a connector delivered a
   * price or any tenant booked a transaction later. No price and no booking therefore lies after the end.
   *
   * @param security  the security
   * @param eventDate the day of the event
   * @param today     the current day in UTC
   * @return the end date; empty when it does not lie before today and before the current active until date
   */
  public Optional<LocalDate> endDate(Security security, LocalDate eventDate, LocalDate today) {
    Integer id = security.getIdSecuritycurrency();
    LocalDate end = Stream
        .of(security.getActiveFromDate(), eventDate, lastDeliveredPrice(id).orElse(null),
            transactionJpaRepository.findMaxTransactionTimeBySecurity(id).map(LocalDateTime::toLocalDate).orElse(null))
        .filter(Objects::nonNull).max(LocalDate::compareTo).orElseThrow();
    return Optional.of(end).filter(
        e -> e.isBefore(today) && (security.getActiveToDate() == null || e.isBefore(security.getActiveToDate())));
  }

  /**
   * Checks the end somebody has chosen for a security right before it is saved.
   *
   * @param security     the security with its present active until date
   * @param activeToDate the chosen end
   * @throws DataViolationException when the security is held or still receives units, or when a price, a transaction or
   *                                its beginning is later than the chosen end
   */
  public void checkEnd(Security security, LocalDate activeToDate) {
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    if (isNeeded(security.getIdSecuritycurrency(), today)) {
      throw new DataViolationException("active.to.date", "gt.defect.end.held", null);
    }
    if (endDate(security, activeToDate, today).filter(activeToDate::equals).isEmpty()) {
      throw new DataViolationException("active.to.date", "gt.defect.end.later", null);
    }
  }

  /**
   * The day of the newest price a connector delivered for the instrument.
   *
   * @param idSecuritycurrency the instrument
   * @return the day, empty when none was ever delivered
   */
  public Optional<LocalDate> lastDeliveredPrice(Integer idSecuritycurrency) {
    return securitycurrencyDefectJpaRepository.findLastConnectorHistoryDates(List.of(idSecuritycurrency)).stream()
        .map(row -> DateBusinessHelper.toLocalDate(row[1])).filter(Objects::nonNull).findFirst();
  }
}
