package grafioschtrader.defect;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import grafiosch.entities.User;
import grafioschtrader.connector.ConnectorHelper;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.gtnet.GTNetSecurityLookupService;
import grafioschtrader.gtnet.model.SecurityGtnetLookupRequest;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.SecurityActionType;

/**
 * Asks other GTNet instances how they load a defective public security and offers what they use as corrections:
 * connectors and product links for defective fields, and the security actions, mergers or the earlier end they
 * recorded for the security as a whole. Kept apart from {@link SecuritycurrencyDefectService}, which the save of an instrument calls, so
 * that the save does not depend on GTNet.
 *
 * <p>
 * ISIN, ticker and currency of a private security never leave this instance: a private security, a currency pair and a
 * security without currency or without both ISIN and ticker get no suggestions, and neither does any security while no
 * other instance offers security metadata.
 * </p>
 */
@Service
public class DefectSuggestionService {

  @Autowired
  private SecuritycurrencyDefectService securitycurrencyDefectService;

  @Autowired
  private GTNetSecurityLookupService gtNetSecurityLookupService;

  @Autowired
  private GlobalparametersService globalparametersService;

  @Autowired
  private SecurityActionJpaRepository securityActionJpaRepository;

  /**
   * Returns every visible defective instrument and whether GTNet can suggest corrections.
   *
   * @param user the caller
   * @return the defective instruments with {@code gtnetSuggestionsAvailable}
   */
  public InstrumentDefectList getVisibleDefects(User user) {
    InstrumentDefectList list = securitycurrencyDefectService.getVisibleDefects(user);
    return new InstrumentDefectList(list.groups, gtNetSecurityLookupService.hasSecurityMetadataSuppliers());
  }

  /**
   * Returns the corrections other GTNet instances offer for the defects of one security. The GTNet lookup runs once for
   * all defects of the security.
   *
   * @param user               the caller
   * @param idSecuritycurrency the instrument
   * @return the suggestions; empty when GTNet cannot be asked for this instrument or knows nothing better
   * @throws SecurityException when the instrument does not exist or is a private security of another tenant
   */
  public List<DefectSuggestion> getSuggestions(User user, Integer idSecuritycurrency) {
    Securitycurrency<?> instrument = securitycurrencyDefectService.loadVisibleInstrument(user, idSecuritycurrency);
    if (!(instrument instanceof Security security) || security.getIdTenantPrivate() != null
        || DefectField.trimToNull(security.getCurrency()) == null
        || DefectField.trimToNull(security.getIsin()) == null
            && DefectField.trimToNull(security.getTickerSymbol()) == null
        || !gtNetSecurityLookupService.hasSecurityMetadataSuppliers()) {
      return List.of();
    }
    List<InstrumentDefect> defects = securitycurrencyDefectService.getDefectGroup(user, idSecuritycurrency).defects;
    if (defects.isEmpty()) {
      return List.of();
    }
    var hits = gtNetSecurityLookupService
        .lookupSecurity(new SecurityGtnetLookupRequest(DefectField.trimToNull(security.getIsin()),
            security.getCurrency(), DefectField.trimToNull(security.getTickerSymbol())))
        .getSecurities();
    List<DefectSuggestion> suggestions = new ArrayList<>(
        DefectSuggestionFilter.suggest(security, defects, hits, (field, id) -> accepts(security, field, id),
            new DefectSuggestionFilter.RetryLimits(globalparametersService.getMaxHistoryRetry(),
                globalparametersService.getMaxIntraRetry(), globalparametersService.getMaxDividendRetry(),
                globalparametersService.getMaxSplitRetry())));
    List<SecurityAction> localActions = DefectField.trimToNull(security.getIsin()) == null ? List.of()
        : securityActionJpaRepository.findByIsinOld(security.getIsin());
    boolean mergerRecordedLocally = localActions.stream().anyMatch(local -> local
        .getActionType() == SecurityActionType.MERGER
        && security.getIdSecuritycurrency().equals(local.getSecurityOld().getIdSecuritycurrency()));
    suggestions.addAll(DefectSuggestionFilter.suggestReplacements(security, hits,
        action -> localActions.stream()
            .anyMatch(local -> action.identifies(local.getActionType(), local.getIsinOld(), local.getActionDate())),
        mergerRecordedLocally, LocalDate.now(ZoneOffset.UTC)));
    return suggestions;
  }

  /**
   * Whether the save of the security would accept the connector in the field: activated, supporting the field and
   * securities, and from {@code gt.force.connector.match >= 1} on supporting the exchange and asset class.
   */
  private boolean accepts(Security security, DefectField field, String idConnector) {
    boolean forceMatch = globalparametersService.getForceConnectorMatch() >= 1;
    return securitycurrencyDefectService.instanceConnectors().stream()
        .anyMatch(fc -> fc.getID().equals(idConnector) && fc.isActivated()
            && fc.getSecuritycurrencyFeedSupport().containsKey(field.getFeedSupport()) && fc.supportsSecurity()
            && (!forceMatch || ConnectorHelper.supportsInstrument(security, fc)));
  }
}
