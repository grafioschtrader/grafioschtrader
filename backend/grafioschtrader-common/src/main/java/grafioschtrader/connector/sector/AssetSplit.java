package grafioschtrader.connector.sector;

/**
 * Allocation of the whole fund in the unit of the answer. A missing stock weight leaves the size of an equity sleeve
 * unknown, whereas a reported zero excludes all of its sector weights.
 *
 * @param complete whether the reported parts account for the whole fund, independently of the sector list
 */
public record AssetSplit(Double stock, Double bond, Double cash, Double other, Double preferred, Double convertible,
    boolean complete) {
}
