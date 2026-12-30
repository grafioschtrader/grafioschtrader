package grafioschtrader.entities;

import java.io.Serializable;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;

import grafiosch.BaseConstants;
import grafiosch.validation.AfterEqual;
import grafioschtrader.GlobalConstants;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.HistoryquoteCreateType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

@Schema(description = "A security split hat not been mapped to security because of performance reason.")
@Entity
@Table(name = Securitysplit.TABNAME)
public class Securitysplit extends DividendSplit implements Serializable {

  public static final String TABNAME = "securitysplit";

  private static final long serialVersionUID = 1L;

  /** A smaller split moves the price no more than a strong trading day does, so its jump cannot be told apart. */
  private static final double MIN_RATIO_FOR_JUMP = 2;

  /**
   * The share of the split's logarithmic price step a daily move may reach without being taken for that step, and by
   * which it may miss the step and still be taken for it.
   */
  private static final double MAX_SHARE_OF_JUMP = 1.0 / 3;

  /** Closes needed from the split date on, because a provider may date the step one trading day later. */
  private static final int MIN_CLOSES_AFTER_SPLIT = 2;

  /** Quotes that repeat or interpolate a price say nothing about how the market took the split. */
  private static final Set<HistoryquoteCreateType> NOT_TRADED = EnumSet.of(HistoryquoteCreateType.FILLED_NON_TRADE_DAY,
      HistoryquoteCreateType.FILLED_CLOSED_LINEAR_TRADING_DAY, HistoryquoteCreateType.FILL_GAP_BY_CONNECTOR);

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Basic(optional = false)
  @Column(name = "id_securitysplit")
  private Integer idSecuritysplit;

  @Schema(description = "The date of the split, on this day the split was carried out before the stock exchange opened")
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Basic(optional = false)
  @NotNull
  @AfterEqual(value = GlobalConstants.OLDEST_TRADING_DAY, format = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "split_date")
  private LocalDate splitDate;

  @Schema(description = "From factor")
  @Basic(optional = false)
  @Column(name = "from_factor")
  @NotNull
  @Min(value = 1)
  @Max(value = 99_999_999)
  private Integer fromFactor;

  @Schema(description = "To factor")
  @Basic(optional = false)
  @Column(name = "to_factor")
  @NotNull
  @Min(value = 1)
  @Max(value = 99_999_999)
  private Integer toFactor;

  public Securitysplit() {
  }

  public Securitysplit(Integer idSecuritycurrency,
      @NotNull @AfterEqual(value = GlobalConstants.OLDEST_TRADING_DAY, format = "yyyy-MM-dd") LocalDate splitDate,
      @NotNull @Min(1) @Max(99_999) Integer fromFactor, @NotNull @Min(1) @Max(99_999) Integer toFactor,
      CreateType createType) {
    super(idSecuritycurrency, createType);
    this.splitDate = splitDate;
    this.fromFactor = fromFactor;
    this.toFactor = toFactor;
  }

  public Integer getIdSecuritysplit() {
    return idSecuritysplit;
  }

  public void setIdSecuritysplit(Integer idSecuritysplit) {
    this.idSecuritysplit = idSecuritysplit;
  }

  /**
   * Tells whether a quote is a price of the market.
   *
   * @param quote the quote
   * @return false for a repeated or interpolated price and for a close that is not positive
   */
  public static boolean isTraded(Historyquote quote) {
    return quote.getClose() > 0 && !NOT_TRADED.contains(quote.getCreateType());
  }

  public LocalDate getSplitDate() {
    return splitDate;
  }

  public void setSplitDate(LocalDate splitDate) {
    this.splitDate = splitDate;
  }

  public Integer getFromFactor() {
    return fromFactor;
  }

  public void setFromFactor(Integer fromFactor) {
    this.fromFactor = fromFactor;
  }

  public Integer getToFactor() {
    return toFactor;
  }

  public void setToFactor(Integer toFactor) {
    this.toFactor = toFactor;
  }

  @Override
  public LocalDate getEventDate() {
    return this.splitDate;
  }

  @JsonIgnore
  public double getFactor() {
    return (double) toFactor / fromFactor;
  }

  /**
   * Tells whether quotes are certainly adjusted for this split. Unadjusted ones jump by the ratio of the split on one
   * day, adjusted ones move only with the market. False means "not certain", never "not adjusted": for a ratio below 2,
   * for a price that moved strongly anyway, and as long as quotes on either side of the split date are missing.
   *
   * @param quotes the quotes of this security around the split date in ascending order of date; those before it should
   *               reach back as far as a partial reload may have replaced them
   * @return true when no daily move comes near the price step of the split
   */
  public boolean isReflectedBy(List<Historyquote> quotes) {
    double step = Math.abs(Math.log(getFactor()));
    if (Math.max(fromFactor, toFactor) < MIN_RATIO_FOR_JUMP * Math.min(fromFactor, toFactor)) {
      return false;
    }
    List<Historyquote> traded = quotes.stream().filter(Securitysplit::isTraded).toList();
    long before = traded.stream().filter(quote -> quote.getDate().isBefore(splitDate)).count();
    if (before == 0 || traded.size() - before < MIN_CLOSES_AFTER_SPLIT) {
      return false;
    }
    for (int i = 1; i < traded.size(); i++) {
      double move = Math.abs(Math.log(traded.get(i).getClose() / traded.get(i - 1).getClose()));
      if (move > step * MAX_SHARE_OF_JUMP) {
        return false;
      }
    }
    return true;
  }

  /**
   * Tells whether quotes are certainly not adjusted for this split, because one of their daily moves comes near its
   * price step. False means "not certain", never "adjusted", and is always the answer for a ratio below 2.
   *
   * @param quotes the quotes of this security a few days around the split date in ascending order of date
   * @return true when the quotes still contain the price step of the split
   */
  public boolean isUnadjustedIn(List<Historyquote> quotes) {
    double step = Math.log(getFactor());
    if (Math.max(fromFactor, toFactor) < MIN_RATIO_FOR_JUMP * Math.min(fromFactor, toFactor)) {
      return false;
    }
    List<Historyquote> traded = quotes.stream().filter(Securitysplit::isTraded).toList();
    for (int i = 1; i < traded.size(); i++) {
      double move = Math.log(traded.get(i).getClose() / traded.get(i - 1).getClose());
      if (Math.abs(move + step) < Math.abs(step) * MAX_SHARE_OF_JUMP) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns the factor for a security split, that happened after toDate.
   *
   * @param idSecuritycurrency The security
   * @param toDate             The transaction time
   * @param securitysplitMap   This map may contain the a list of splits for different securities.
   *
   * @return In a case of a split it returns a value greater > 1, for example a split of 2 returns 2. Normally the
   *         transaction units must be multiplied by this factor when the transaction time happened before the split
   *         date.
   *
   */
  public static double calcSplitFatorForFromDate(Integer idSecuritycurrency, LocalDate toDate,
      Map<Integer, List<Securitysplit>> securitysplitMap) {
    return calcSplitFatorForFromDate(securitysplitMap.get(idSecuritycurrency), toDate);
  }

  public static double calcSplitFatorForFromDate(List<Securitysplit> securitysplitList, LocalDate toDate) {
    double factor = 1;

    if (securitysplitList != null) {
      for (Securitysplit securitySplit : securitysplitList) {
        if (toDate.isBefore(securitySplit.getSplitDate())) {
          factor *= securitySplit.getFactor();
        }
      }
    }
    return factor;
  }

  /**
   * Returns the factor for a security split between a from data an to date.
   *
   * @param idSecuritycurrency the security‐currency ID whose split events to look up; should match a key in
   *                           {@code securitysplitMap}
   * @param fromDate           the lower bound (exclusive) for considering split events; must not be null
   * @param toDate             the upper bound (exclusive) for the first factor calculation; if null, all splits after
   *                           {@code fromDate} are included in {@code fromToDateFactor}
   * @param securitysplitMap   a map from security IDs to lists of {@link Securitysplit} records; may be null or contain
   *                           no entry for the given ID
   * @return In a case of a split it returns a value greater > 1, for example a split of 2 returns 2. Normally the
   *         transaction units must be multiplied by this factor when the transaction time happened before the split
   *         date.
   *
   */
  public static SplitFactorAfterBefore calcSplitFatorForFromDateAndToDate(Integer idSecuritycurrency,
      LocalDate fromDate, LocalDate toDate, Map<Integer, List<Securitysplit>> securitysplitMap) {
    SplitFactorAfterBefore splitFactorAfterBefore = new SplitFactorAfterBefore();
    List<Securitysplit> securitysplitList = securitysplitMap.get(idSecuritycurrency);

    if (securitysplitList != null) {
      for (Securitysplit securitySplit : securitysplitList) {
        if (securitySplit.getSplitDate().isAfter(fromDate)) {
          if (toDate == null || securitySplit.getSplitDate().isBefore(toDate)) {
            splitFactorAfterBefore.fromToDateFactor *= securitySplit.getFactor();
          } else {
            splitFactorAfterBefore.toDateUntilNow *= securitySplit.getFactor();
          }
        }
      }
    }
    return splitFactorAfterBefore;
  }

  @Override
  public Integer getId() {
    return idSecuritysplit;
  }

  @Override
  public String toString() {
    return "Securitysplit [idSecuritysplit=" + idSecuritysplit + ", splitDate=" + splitDate + ", fromFactor="
        + fromFactor + ", toFactor=" + toFactor + ", idSecuritycurrency=" + idSecuritycurrency + ", createType="
        + createType + "]";
  }

  public static class SplitFactorAfterBefore {
    public double fromToDateFactor = 1.0;
    public double toDateUntilNow = 1.0;
  }

}
