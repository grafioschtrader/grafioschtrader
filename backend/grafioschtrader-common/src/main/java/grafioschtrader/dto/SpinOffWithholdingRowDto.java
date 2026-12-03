package grafioschtrader.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One child booking of the tenant's active application of a spin-off, with the tax withheld on it.
 *
 * @param idTransaction the child booking
 * @param securityName  the name of the target
 * @param isin          the ISIN of the target
 * @param accountName   the securities account of the booking
 * @param cashCurrency  the currency of the cash account, in which the tax is given
 * @param taxAmount     the withheld tax in the currency of the cash account, 0 when none
 * @param distribution  whether the target is currently taxed as a distribution, the only treatment that allows a tax
 *                      above 0
 */
@Schema(description = "Child booking of an applied spin-off with the withheld tax in the currency of the cash account")
public record SpinOffWithholdingRowDto(Integer idTransaction, String securityName, String isin, String accountName,
    String cashCurrency, double taxAmount, boolean distribution) {
}
