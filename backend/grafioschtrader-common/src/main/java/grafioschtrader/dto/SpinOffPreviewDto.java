package grafioschtrader.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
import grafioschtrader.types.TransactionType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Proposed spin-off bookings for the current tenant: the targets with their prices and one row per securities account
 * with the amounts of every leg.
 *
 * @param actionDate     the ex-date
 * @param parentClose    the parent close on the ex-date in the share basis of that day
 * @param parentCurrency the currency of the parent
 * @param planVersion    fingerprint of everything that feeds the amounts; applying requires the same value
 * @param targets        the targets of the action, ordered like its allotments
 * @param accounts       one row per entitled securities account
 */
@Schema(description = "Proposed spin-off bookings for the current tenant")
public record SpinOffPreviewDto(@JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate actionDate,
    double parentClose, String parentCurrency, String planVersion, List<Target> targets, List<Account> accounts) {

  /** Book the legs, connect the own purchases without splitting the cost of the parent, or leave the account alone. */
  public enum Decision {
    BOOK, LINK, SKIP
  }

  /**
   * One target with the price the legs use.
   *
   * @param priceDate  the day of the first valid close of the target within ten days from the ex-date
   * @param close      that close in the share basis of the ex-date
   * @param fxToParent the exchange rate from the target currency to the parent currency on the price date
   */
  public record Target(Integer idSecuritycurrency, String isin, String name, String currency, int fromFactor,
      int toFactor, @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate priceDate, double close,
      double fxToParent, double costAllocation, SpinOffTaxTreatmentDe taxTreatmentDe) {
  }

  /**
   * One securities account with the parent legs, the targets and the proposed decision.
   *
   * @param parentRate       exchange rate from the parent currency to the cash account currency on the ex-date
   * @param targets          the targets in this account, ordered like the targets of the preview
   * @param parentCandidates own bookings of the parent around the ex-date
   * @param linked           the own bookings that {@code LINK} connects: one purchase per target and, when recorded,
   *                         the sale and the repurchase of the parent; empty when they were not recognized
   */
  public record Account(Integer idSecurityaccount, String accountName, String cashCurrency, double parentUnits,
      double parentRate, double saleAmount, double repurchaseAmount, List<AccountTarget> targets,
      List<Candidate> parentCandidates, List<Candidate> linked, Decision decision) {
  }

  /**
   * One target in one securities account.
   *
   * @param units        allotted units, fractions included
   * @param fraction     the fractional part of the units
   * @param rate         exchange rate from the target currency to the cash account currency on the ex-date
   * @param amount       the cash account amount of the child leg before any withheld tax
   * @param roundingDiff the deviation of the amount from the direct conversion, null when there is none
   * @param recorded     whether an own booking of the allotment was found around the ex-date
   * @param candidates   own bookings of the target around the ex-date
   */
  public record AccountTarget(Integer idSecuritycurrency, double units, double fraction, double rate, double amount,
      Double roundingDiff, boolean recorded, List<Candidate> candidates) {
  }

  public record Candidate(Integer idTransaction,
      @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_ISO) LocalDateTime transactionTime,
      Integer idSecuritycurrency, TransactionType type, Double units, Double quotation) {
  }
}
