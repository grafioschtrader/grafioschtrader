package grafioschtrader.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import grafioschtrader.dto.SecuritysplitDeleteAndCreateMultiple;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.gtnet.model.SplitGtnetDTO;

public interface SecuritysplitJpaRepositoryCustom {

  Map<Integer, List<Securitysplit>> getSecuritysplitMapByIdSecuritycashaccount(Integer idSecuritycashaccount);

  Map<Integer, List<Securitysplit>> getSecuritysplitMapByIdWatchlist(Integer idWatchlist);

  Map<Integer, List<Securitysplit>> getSecuritysplitMapByIdSecuritycurrency(Integer idSecuritycurrency);

  Map<Integer, List<Securitysplit>> getSecuritysplitMapByIdTenant(Integer idTenant);

  List<Securitysplit> deleteAndCreateMultiple(
      SecuritysplitDeleteAndCreateMultiple securitysplitDeleteAndCreateMultiple);

  /**
   * If the split comes from a split calendar, it may take a few days until the split is also mapped to the
   * corresponding security at the data provider. Thus, the data provider must be queried periodically for the requested
   * split. It is possible that the split from the calendar was internally assigned to a wrong security, therefore the
   * repetitive query is terminated after a certain time.
   */
  List<String> loadAllSplitDataFromConnectorForSecurity(Security security, LocalDate requestedSplitdate);

  /**
   * Reads the splits of a spin-off parent through its split connector and replaces the connector-created ones, without
   * checking whether the history must be reloaded. The parent refresh reloads the history itself right afterwards, in
   * its own transaction, so a reload started here would run concurrently with it.
   *
   * @param security the spin-off parent
   * @return error messages of the connector, empty on success
   */
  List<String> loadSplitDataOfSpinOffParent(Security security);

  /**
   * Stores the splits another GTNet instance delivered for a new security, as if its split connector had read them, so
   * that the connector may replace them later. Call it after the price history was loaded: a split is left out when the
   * stored prices still jump by its ratio, because converting the units as well would falsify every value before it. A
   * split outside the permitted ranges or in the future is left out too.
   *
   * @param security the new security
   * @param splits   the received splits
   * @return true when all of them were taken over, also when there were none
   */
  boolean takeOverSplitsOfPeer(Security security, List<SplitGtnetDTO> splits);

  /**
   * Loads the historical price data of a security if it reflects the split, otherwise another task is created for the
   * future which repeats this process. No such task is created when the stored history already reflects the split or
   * when one is already waiting for the security.
   */
  public void historicalDataUpdateWhenAdjusted(Security security, List<Securitysplit> securitysplits,
      Optional<LocalDate> youngestSplitDate, boolean requireHoldingBuild, boolean originSplitCalendar) throws Exception;
}
