package grafioschtrader.dto;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.dto.SpinOffPreviewDto.Candidate;
import grafioschtrader.types.IsinChangePriceSource;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Proposed bookings of an ISIN change for the current tenant, one row per securities account that it changes.
 *
 * @param actionDate        the date of the ISIN change
 * @param oldName           the name of the old security
 * @param oldIsin           its ISIN
 * @param oldCurrency       its currency, in which the price is quoted
 * @param newName           the name of the successor
 * @param newIsin           its ISIN
 * @param fromFactor        old units of the ratio, null when the units stay the same
 * @param toFactor          new units of the ratio, null when the units stay the same
 * @param fractionPrice     the price at which a fraction is settled in cash, null when fractions are delivered
 * @param price             the price of one old unit on the action date, null when none is needed and none exists
 * @param priceSource       where this price comes from
 * @param priceDate         the day of the closing price used, null for the exchange value of the fraction price
 * @param movedTransactions the transactions after the action date that move to the successor, in all accounts
 * @param planVersion       fingerprint of everything that is booked, linked or moved; applying requires the same value
 * @param accounts          one row per securities account
 */
@Schema(description = "Proposed bookings of an ISIN change for the current tenant")
public record IsinChangePreviewDto(@JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate actionDate,
    String oldName, String oldIsin, String oldCurrency, String newName, String newIsin, Integer fromFactor,
    Integer toFactor, Double fractionPrice, Double price, IsinChangePriceSource priceSource,
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate priceDate, int movedTransactions,
    String planVersion, List<Account> accounts) {

  /** What applying does in a securities account; the names are the keys of the texts shown. */
  public enum Step {
    /** Sale of the old and purchase of the new security are booked. */
    ISIN_CHANGE_BOOK,
    /** The sale and the purchase the user entered are connected and keep their amounts. */
    ISIN_CHANGE_LINK,
    /** A pair the system created before, whose application was lost, is taken over and priced again. */
    ISIN_CHANGE_TAKE_OVER,
    /** The user entered the pair, but one side is connected to another booking; it stays as it is. */
    ISIN_CHANGE_KEEP,
    /** The account held nothing on the action date; only its later transactions move. */
    ISIN_CHANGE_MOVE
  }

  /**
   * One securities account.
   *
   * @param cashCurrency      the currency of the cash account of the pair, null when no pair is booked
   * @param units             the old units on the action date, those of the own sale when the pair exists already
   * @param newUnits          the units of the successor, fraction included
   * @param fraction          the fraction that is sold at the fraction price, 0 when there is none
   * @param amount            the amount of the sale and of the purchase in the cash currency, null when none is booked
   * @param movedTransactions the transactions after the action date that move to the successor
   * @param recognized        the sale and the purchase that already carried out the ISIN change
   */
  public record Account(Integer idSecurityaccount, String accountName, String cashCurrency, double units,
      double newUnits, double fraction, Double amount, int movedTransactions, List<Candidate> recognized, Step step) {
  }
}
