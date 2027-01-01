/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */

package grafioschtrader.entities;

import java.io.Serializable;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import org.hibernate.annotations.CacheConcurrencyStrategy;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;

import grafiosch.BaseConstants;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertyOnlyCreation;
import grafiosch.common.PropertySelectiveUpdatableOrWhenNull;
import grafiosch.config.JacksonConfig;
import grafiosch.entities.Auditable;
import grafiosch.validation.WebUrl;
import grafioschtrader.GlobalConstants;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Basic;
import jakarta.persistence.Cacheable;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

@Schema(description = "Contains a stock exchange")
@Entity
@Table(name = Stockexchange.TABNAME)
@Cacheable
@org.hibernate.annotations.Cache(usage = CacheConcurrencyStrategy.READ_WRITE)
public class Stockexchange extends Auditable implements Serializable {

  public static final String TABNAME = "stockexchange";

  private static final long serialVersionUID = 1L;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_stockexchange")
  private Integer idStockexchange;

  @Schema(description = "The market identifier code (MIC) for this stock exchanges. It must be unique")
  @Column(name = "mic")
  @Size(min = 4, max = 4)
  @PropertySelectiveUpdatableOrWhenNull
  private String mic;

  @Schema(description = "The name of the stock exchange")
  @Basic(optional = false)
  @Column(name = "name")
  @NotBlank
  @Size(min = 2, max = 32)
  @PropertyAlwaysUpdatable
  private String name;

  @Schema(description = "The country code of this exchange")
  @NotBlank
  @Column(name = "country_code")
  @PropertyAlwaysUpdatable
  private String countryCode;

  @Schema(description = """
      For an exchange without publicly available quote data, the period quotes entered by the user are used. It stays
      changeable as long as no security references this exchange; the first assigned security locks it, because the
      already recorded prices would otherwise become unusable.""")
  @Basic(optional = false)
  @Column(name = "no_market_value")
  @PropertyAlwaysUpdatable
  private boolean noMarketValue;

  @Schema(description = "Defines whether secondary trading is supported by this exchange")
  @Basic(optional = false)
  @Column(name = "secondary_market")
  @PropertyAlwaysUpdatable
  private boolean secondaryMarket;

  @Schema(description = "The official opening time of this stock exchange")
  @Basic(optional = false)
  @Column(name = "time_open")
  @JsonFormat(pattern = "HH:mm")
  @JsonDeserialize(using = JacksonConfig.FlexibleLocalTimeDeserializer.class)
  @NotNull
  @PropertyAlwaysUpdatable
  private LocalTime timeOpen;

  @Schema(description = "The official time of the close of trading of this stock exchange")
  @Basic(optional = false)
  @Column(name = "time_close")
  @JsonFormat(pattern = "HH:mm")
  @JsonDeserialize(using = JacksonConfig.FlexibleLocalTimeDeserializer.class)
  @NotNull
  @PropertyAlwaysUpdatable
  private LocalTime timeClose;

  @Schema(description = "Local close of the regular equity session for price comparisons. Defaults to timeClose.")
  @Column(name = "regular_close")
  @JsonFormat(pattern = "HH:mm")
  @JsonDeserialize(using = JacksonConfig.FlexibleLocalTimeDeserializer.class)
  @PropertyAlwaysUpdatable
  private LocalTime regularClose;

  @Schema(description = "The time zone of this stock exchange")
  @Basic(optional = false)
  @NotNull
  @Size(min = 1, max = 50)
  @Column(name = "time_zone")
  @PropertyOnlyCreation
  private String timeZone;

  @Schema(description = "ID of the index through which the trading calendar receives its update")
  @PropertyAlwaysUpdatable
  @Column(name = "id_index_upd_calendar")
  private Integer idIndexUpdCalendar;

  @Schema(description = """
      ID of the trading calendar rule set from which the closures of this exchange are calculated. It is the
      alternative to deriving them from the quotes of a reference index, so this and idIndexUpdCalendar are mutually
      exclusive; at most one of the two may be set. The same rule set may be used by any number of exchanges.""")
  @PropertyAlwaysUpdatable
  @Column(name = "id_trading_calendar_rule_set")
  private Integer idTradingCalendarRuleSet;

  @Schema(description = "Until this date, the update of the trading calendar was performed via the index. This date is set by the system")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "max_calendar_upd_date")
  private LocalDate maxCalendarUpdDate;

  @Schema(description = "When was the last update performed for this stock exchange ")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT)
  @Column(name = "last_direct_price_update")
  private LocalDateTime lastDirectPriceUpdate;

  @Schema(description = "HTML link to the website of the exchange")
  @Size(max = GlobalConstants.FIELD_SIZE_MAX_Stockexchange_Website)
  @Column(name = "website")
  @WebUrl
  @PropertyAlwaysUpdatable
  private String website;

  @Transient
  private String nameIndexUpdCalendar;

  @Transient
  private String nameTradingCalendarRuleSet;

  public Stockexchange() {
  }

  /** Makes a new exchange immediately eligible for a direct price update, matching its database default. */
  @PrePersist
  protected void initializeLastDirectPriceUpdate() {
    if (lastDirectPriceUpdate == null) {
      lastDirectPriceUpdate = LocalDateTime.now().minusHours(72);
    }
  }

  public Stockexchange(@Size(min = 4, max = 4) String mic, @NotBlank @Size(min = 2, max = 32) String name,
      @NotBlank String countryCode, boolean noMarketValue, boolean secondaryMarket, @NotNull LocalTime timeOpen,
      @NotNull LocalTime timeClose, @NotNull @Size(min = 1, max = 50) String timeZone,
      @Size(max = 128) String website) {
    super();
    this.mic = mic;
    this.name = name;
    this.countryCode = countryCode;
    this.noMarketValue = noMarketValue;
    this.secondaryMarket = secondaryMarket;
    this.timeOpen = timeOpen;
    this.timeClose = timeClose;
    this.timeZone = timeZone;
    this.website = website;
  }

  public String getMic() {
    return mic;
  }

  public void setMic(String mic) {
    this.mic = mic;
  }

  public String getTimeZone() {
    return timeZone;
  }

  public void setTimeZone(String timeZone) {
    this.timeZone = timeZone;
  }

  public Integer getIdStockexchange() {
    return idStockexchange;
  }

  public void setIdStockexchange(Integer idStockexchange) {
    this.idStockexchange = idStockexchange;
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public String getCountryCode() {
    return countryCode;
  }

  public void setCountryCode(String countryCode) {
    this.countryCode = countryCode;
  }

  public boolean isSecondaryMarket() {
    return secondaryMarket;
  }

  public void setSecondaryMarket(boolean secondaryMarket) {
    this.secondaryMarket = secondaryMarket;
  }

  public boolean isNoMarketValue() {
    return noMarketValue;
  }

  public void setNoMarketValue(boolean noMarketValue) {
    this.noMarketValue = noMarketValue;
  }

  public LocalTime getTimeClose() {
    return timeClose;
  }

  public void setTimeClose(LocalTime timeClose) {
    this.timeClose = timeClose;
  }

  public LocalTime getRegularClose() {
    return regularClose;
  }

  public void setRegularClose(LocalTime regularClose) {
    this.regularClose = regularClose;
  }

  public LocalTime getTimeOpen() {
    return timeOpen;
  }

  public void setTimeOpen(LocalTime timeOpen) {
    this.timeOpen = timeOpen;
  }

  public Integer getIdIndexUpdCalendar() {
    return idIndexUpdCalendar;
  }

  public void setIdIndexUpdCalendar(Integer idIndexUpdCalendar) {
    this.idIndexUpdCalendar = idIndexUpdCalendar;
  }

  public String getNameIndexUpdCalendar() {
    return nameIndexUpdCalendar;
  }

  public void setNameIndexUpdCalendar(String nameIndexUpdCalendar) {
    this.nameIndexUpdCalendar = nameIndexUpdCalendar;
  }

  public Integer getIdTradingCalendarRuleSet() {
    return idTradingCalendarRuleSet;
  }

  public void setIdTradingCalendarRuleSet(Integer idTradingCalendarRuleSet) {
    this.idTradingCalendarRuleSet = idTradingCalendarRuleSet;
  }

  public String getNameTradingCalendarRuleSet() {
    return nameTradingCalendarRuleSet;
  }

  public void setNameTradingCalendarRuleSet(String nameTradingCalendarRuleSet) {
    this.nameTradingCalendarRuleSet = nameTradingCalendarRuleSet;
  }

  public LocalDate getMaxCalendarUpdDate() {
    return maxCalendarUpdDate;
  }

  public void setMaxCalendarUpdDate(LocalDate maxCalendarUpdDate) {
    this.maxCalendarUpdDate = maxCalendarUpdDate;
  }

  public LocalDateTime getLastDirectPriceUpdate() {
    return lastDirectPriceUpdate;
  }

  public void setLastDirectPriceUpdate(LocalDateTime lastDirectPriceUpdate) {
    this.lastDirectPriceUpdate = lastDirectPriceUpdate;
  }

  public String getWebsite() {
    return website;
  }

  public void setWebsite(String website) {
    this.website = website;
  }

  @Override
  public Integer getId() {
    return this.idStockexchange;
  }

  /**
   * Date up to which the trading calendar of this exchange is derived, and therefore the last date on which a missing
   * price may be attributed to a trading day rather than to an unknown exchange holiday.
   * <p>
   * Falls back to yesterday when no calendar source ever ran, which is the same fallback the calendar driven queries
   * apply. Note that the meaning of {@code maxCalendarUpdDate} differs by calendar source: an index derived exchange
   * carries the last quote date of its reference index and therefore lags, while a rule set derived exchange carries
   * the end of the generated period, which lies in the future.
   *
   * @return the last date the calendar of this exchange is known for
   */
  @JsonIgnore
  public LocalDate getCalendarKnownUntil() {
    return maxCalendarUpdDate == null ? LocalDate.now().minusDays(1) : maxCalendarUpdDate;
  }

  @JsonFormat(pattern = GlobalConstants.STARNDARD_LOCAL_TIME)
  public LocalTime getLocalTime() {
    return LocalTime.now(ZoneId.of(timeZone));
  }

  /**
   * Returns the most recent close of this exchange whose prices the data sources are expected to have, because at least
   * {@link GlobalConstants#WAIT_AFTER_SE_CLOSE_FOR_UPDATE_IN_MINUTES} have passed since. Saturdays and Sundays have no
   * close. Exchange holidays are not known here, so the date may be one.
   *
   * @param now the point in time to look back from
   * @return date and time of the close in the time zone of the exchange
   */
  public LocalDateTime getLastSettledClose(Instant now) {
    LocalDateTime latestClose = now.atZone(ZoneId.of(timeZone)).toLocalDateTime()
        .minusMinutes(GlobalConstants.WAIT_AFTER_SE_CLOSE_FOR_UPDATE_IN_MINUTES);
    LocalDate day = latestClose.toLocalTime().isBefore(timeClose) ? latestClose.toLocalDate().minusDays(1)
        : latestClose.toLocalDate();
    while (isWeekend(day)) {
      day = day.minusDays(1);
    }
    return LocalDateTime.of(day, timeClose);
  }

  /**
   * Returns when the prices of the next close can be requested, which is the waiting time after that close.
   *
   * @param now the point in time to look ahead from
   * @return the first such point in time after {@code now}
   */
  public Instant getNextPriceUpdateTime(Instant now) {
    LocalDate day = getLastSettledClose(now).toLocalDate().plusDays(1);
    while (isWeekend(day)) {
      day = day.plusDays(1);
    }
    return LocalDateTime.of(day, timeClose).plusMinutes(GlobalConstants.WAIT_AFTER_SE_CLOSE_FOR_UPDATE_IN_MINUTES)
        .atZone(ZoneId.of(timeZone)).toInstant();
  }

  /**
   * Determines whether the prices of the most recent close can be requested but have not been yet.
   *
   * @param now the point in time of the check
   * @return true when no price update ran since the waiting time after that close is over
   */
  public boolean isPriceUpdateDue(Instant now) {
    return !isSessionCoveredByLastPriceUpdate(getLastSettledClose(now).toLocalDate());
  }

  private static boolean isWeekend(LocalDate day) {
    return day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY;
  }

  /**
   * Tells whether the closing price of a session should already be stored, because the last direct price update of this
   * exchange ran late enough after that session. The background update waits
   * {@link GlobalConstants#WAIT_AFTER_SE_CLOSE_FOR_UPDATE_IN_MINUTES} after the close before it asks the data sources,
   * so a run that came earlier is not taken as proof that the session was delivered.
   *
   * @param session the trading day of this exchange
   * @return true when the last price update ran at least the waiting time after the close of the session, false when it
   *         ran earlier or never
   */
  @JsonIgnore
  public boolean isSessionCoveredByLastPriceUpdate(LocalDate session) {
    if (lastDirectPriceUpdate == null) {
      return false;
    }
    ZoneId zoneLocal = ZoneId.of(timeZone);
    LocalDateTime ldpuLocal = lastDirectPriceUpdate.atZone(ZoneOffset.UTC).withZoneSameInstant(zoneLocal)
        .toLocalDateTime();
    return !LocalDateTime.of(session, timeClose).plusMinutes(GlobalConstants.WAIT_AFTER_SE_CLOSE_FOR_UPDATE_IN_MINUTES)
        .isAfter(ldpuLocal);
  }

  @JsonIgnore
  public int getTimeDifferenceFromUTCInSeconds() {
    ZoneId zoneId = ZoneId.of(timeZone);
    ZonedDateTime nowInZone = ZonedDateTime.now(zoneId);
    ZoneOffset offset = nowInZone.getOffset();
    return offset.getTotalSeconds();
  }

  @Override
  public String toString() {
    return "Stockexchange [idStockexchange=" + idStockexchange + ", mic=" + mic + ", name=" + name + ", countryCode="
        + countryCode + ", noMarketValue=" + noMarketValue + ", secondaryMarket=" + secondaryMarket + ", timeOpen="
        + timeOpen + ", timeClose=" + timeClose + ", MIC=" + mic + ", timeZone=" + timeZone + ", idIndexUpdCalendar="
        + idIndexUpdCalendar + ", lastDirectPriceUpdate=" + lastDirectPriceUpdate + ", website=" + website
        + ", nameIndexUpdCalendar=" + nameIndexUpdCalendar + "]";
  }

}
