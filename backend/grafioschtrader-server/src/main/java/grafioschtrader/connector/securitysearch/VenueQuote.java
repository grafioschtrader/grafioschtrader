package grafioschtrader.connector.securitysearch;

import java.time.LocalDate;

/**
 * The last price of an instrument at one trading venue, as a data provider lists it.
 *
 * @param exchangeCode  code of the venue; Consorsbank and onvista use the same codes, e.g. {@code STU} or {@code HAM}
 * @param venueName     name of the venue, e.g. {@code Hamburg}
 * @param mic           MIC of the GT stock exchange behind the code; null when the code has none or several
 * @param currency      currency of the price as the provider writes it, including minor units such as {@code GBp}
 * @param lastPriceDate day of the last price in UTC; null when the provider names none
 * @param lastPrice     the last price, may be null
 * @param volume4Weeks  units traded within four weeks; null when the provider does not deliver it
 */
public record VenueQuote(String exchangeCode, String venueName, String mic, String currency, LocalDate lastPriceDate,
    Double lastPrice, Double volume4Weeks) {
}
