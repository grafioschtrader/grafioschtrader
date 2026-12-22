package grafioschtrader.defect;

import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.repository.DividendJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.HistoryquotePeriodJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.WatchlistJpaRepository;

/**
 * Deletes a defective security from the instrument defects tab: an instrument whose data provider disappeared and that
 * nobody uses any more. Unlike the deletion in a watchlist, watchlists do not keep it; it is removed from the
 * watchlists of every tenant, which the client confirms separately. Any other reference keeps the security, see
 * {@link SecurityJpaRepository#countUsagesOutsideWatchlists}.
 */
@Service
public class InstrumentDeletionService {

  @Autowired
  private SecuritycurrencyDefectService securitycurrencyDefectService;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private WatchlistJpaRepository watchlistJpaRepository;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private HistoryquotePeriodJpaRepository historyquotePeriodJpaRepository;

  @Autowired
  private DividendJpaRepository dividendJpaRepository;

  @Autowired
  private SecuritysplitJpaRepository securitysplitJpaRepository;

  /**
   * Tells whether the caller may delete the instrument and from how many watchlists it would be removed.
   *
   * @param user               the caller
   * @param idSecuritycurrency the instrument of the defects tab
   * @return the check; never deletable for a currency pair
   * @throws SecurityException when the caller may not see the instrument
   */
  public InstrumentDeletionCheck check(User user, Integer idSecuritycurrency) {
    Securitycurrency<?> instrument = securitycurrencyDefectService.loadVisibleInstrument(user, idSecuritycurrency);
    List<Integer> watchlistTenants = watchlistJpaRepository.findTenantsOfWatchlistsContaining(idSecuritycurrency);
    int otherTenants = (int) watchlistTenants.stream().filter(t -> !t.equals(user.getIdTenant())).count();
    boolean deletable = instrument instanceof Security security
        && UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, security)
        && securityJpaRepository.countUsagesOutsideWatchlists(idSecuritycurrency) == 0;
    return new InstrumentDeletionCheck(deletable, watchlistTenants.size(), otherTenants);
  }

  /**
   * Removes the security from every watchlist and deletes it with the data it owns: prices, dividends, splits and price
   * periods. The remaining dependent rows, such as stored defects or sector data, go with it by cascade.
   *
   * @param user               the caller, who must be allowed to edit the security
   * @param idSecuritycurrency the security
   * @throws DataViolationException when it is not a security the caller may delete or something besides watchlists
   *                                refers to it
   */
  @Transactional
  public void delete(User user, Integer idSecuritycurrency) {
    if (!check(user, idSecuritycurrency).deletable()) {
      throw new DataViolationException("id.securitycurrency", "gt.instrument.defect.not.deletable", null);
    }
    watchlistJpaRepository.removeFromAllWatchlists(idSecuritycurrency);
    historyquoteJpaRepository.removeAllSecurityHistoryquote(idSecuritycurrency);
    historyquotePeriodJpaRepository.deleteByIdSecuritycurrency(idSecuritycurrency);
    dividendJpaRepository.deleteByIdSecuritycurrency(idSecuritycurrency);
    securitysplitJpaRepository.deleteByIdSecuritycurrency(idSecuritycurrency);
    securityJpaRepository.deleteById(idSecuritycurrency);
  }
}
