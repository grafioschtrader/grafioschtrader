package grafioschtrader.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.TransactionType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Proposed merger bookings for the current tenant: the terms of the action, the successor price and one row per
 * entitled securities account with the amounts of every booking.
 *
 * @param actionDate         the day the merger takes effect
 * @param oldCurrency        the currency of the old security, in which the cash amount is paid
 * @param cashAmount         the cash per old unit, null for a merger in shares only
 * @param fromFactor         old units of the ratio, null for a merger in cash only
 * @param toFactor           successor units of the ratio, null for a merger in cash only
 * @param fractionPrice      the price at which a fraction of the successor is settled, null when fractions are
 *                           delivered
 * @param successorIsin      the ISIN of the successor, null for a merger in cash only
 * @param successorName      the name of the successor
 * @param successorCurrency  the currency of the successor
 * @param successorClose     the successor's first valid close from the action date, in the share basis of that day
 * @param successorPriceDate the day of that close
 * @param planVersion        fingerprint of everything that feeds the amounts; applying requires the same value
 * @param accounts           one row per entitled securities account
 */
@Schema(description = "Proposed merger bookings for the current tenant")
public record MergerPreviewDto(@JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate actionDate,
    String oldCurrency, Double cashAmount, Integer fromFactor, Integer toFactor, Double fractionPrice,
    String successorIsin, String successorName, String successorCurrency, Double successorClose,
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate successorPriceDate, String planVersion,
    List<Account> accounts) {

  /** What happens with one securities account. */
  public enum Decision {
    /** Books the sale, the purchase and the fraction. */
    BOOK,
    /** Connects the sale and purchase the user recorded. */
    LINK,
    /** Leaves the account alone. */
    SKIP
  }

  /**
   * One securities account with the amounts of its bookings and the proposed decision. Amounts are in the currency of
   * the cash account and positive as an inflow.
   *
   * @param units          n, the entitled old units at the end of the day before the action date
   * @param successorUnits the successor units, fraction included
   * @param fraction       the fraction of the successor sold at the fraction price, 0 when there is none
   * @param cashPart       C, the cash part
   * @param saleAmount     S, the sale of the old position
   * @param purchaseAmount B, the purchase of the successor, negative
   * @param fractionAmount F, the sale of the fraction
   * @param roundingDiff   the deviation of the sale from the direct conversion, null when there is none
   * @param linkSale       the own sale of the old position that LINK connects, null when none was recognized
   * @param linkPurchase   the own purchase of the successor that LINK connects, null when none was recognized
   * @param candidates     own bookings of the old security and the successor around the action date
   * @param decision       the proposed decision
   */
  public record Account(Integer idSecurityaccount, String accountName, String cashCurrency, double units,
      double successorUnits, double fraction, double cashPart, double saleAmount, double purchaseAmount,
      double fractionAmount, Double roundingDiff, Integer linkSale, Integer linkPurchase, List<Candidate> candidates,
      Decision decision) {
  }

  /** An own booking of the old security or the successor around the action date. */
  public record Candidate(Integer idTransaction,
      @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_ISO) LocalDateTime transactionTime,
      Integer idSecuritycurrency, TransactionType type, Double units, Double quotation) {
  }
}
