package grafioschtrader.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Corrected tax withheld on one child booking of an applied spin-off.
 *
 * @param idTransaction the child booking
 * @param taxAmount     the withheld amount in the currency of the cash account, at least 0
 */
@Schema(description = "Corrected withheld tax of one spin-off child booking, in the currency of the cash account")
public record SpinOffWithholdingDto(Integer idTransaction, Double taxAmount) {
}
