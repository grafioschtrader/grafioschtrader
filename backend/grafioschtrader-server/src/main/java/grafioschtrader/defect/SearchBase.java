package grafioschtrader.defect;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.entities.Security;
import grafioschtrader.types.DistributionFrequency;

/**
 * The values of a security a search started from. What it found about the exchange, the marking as without price data
 * and the distribution frequency holds only as long as they are unchanged. ISIN and exchange are columns of the stored
 * result.
 *
 * @param currency              the currency
 * @param idConnectorHistory    the history connector
 * @param urlHistoryExtend      its URL extension, null for an empty one
 * @param idConnectorIntra      the intraday connector
 * @param urlIntraExtend        its URL extension, null for an empty one
 * @param idConnectorDividend   the dividend connector
 * @param urlDividendExtend     its URL extension, null for an empty one
 * @param distributionFrequency the distribution frequency
 * @param lastDeliveredPrice    the day of the newest price a connector delivered, null when there was none
 */
record SearchBase(String currency, String idConnectorHistory, String urlHistoryExtend, String idConnectorIntra,
    String urlIntraExtend, String idConnectorDividend, String urlDividendExtend,
    DistributionFrequency distributionFrequency,
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate lastDeliveredPrice) {

  static SearchBase of(Security security, LocalDate lastDeliveredPrice) {
    return new SearchBase(security.getCurrency(), security.getIdConnectorHistory(),
        DefectField.trimToNull(security.getUrlHistoryExtend()), security.getIdConnectorIntra(),
        DefectField.trimToNull(security.getUrlIntraExtend()), security.getIdConnectorDividend(),
        DefectField.trimToNull(security.getUrlDividendExtend()), security.getDistributionFrequency(),
        lastDeliveredPrice);
  }

  /**
   * Whether the security still has these values and no connector has delivered a price since.
   *
   * @param security             the security in its present state
   * @param newestDeliveredPrice the day of its newest delivered price now, null when there is none
   */
  boolean isUnchanged(Security security, LocalDate newestDeliveredPrice) {
    return equals(of(security, lastDeliveredPrice)) && (newestDeliveredPrice == null
        || lastDeliveredPrice != null && !newestDeliveredPrice.isAfter(lastDeliveredPrice));
  }
}
