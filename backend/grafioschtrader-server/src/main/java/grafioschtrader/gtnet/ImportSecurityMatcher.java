package grafioschtrader.gtnet;

import java.util.List;

import org.springframework.stereotype.Service;

import grafioschtrader.entities.GTNetSecurityImpPos;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.repository.SecurityJpaRepository;

/**
 * Decides which security a position of the GTNet security import means. A stated ISIN alone identifies it, because an
 * ISIN change leaves the ticker as it is: matched by ticker, the position of the successor would be linked to the
 * replaced security. The ticker counts only for a position without an ISIN.
 */
@Service
public class ImportSecurityMatcher {

  private final SecurityJpaRepository securities;

  public ImportSecurityMatcher(SecurityJpaRepository securities) {
    this.securities = securities;
  }

  /**
   * Leaves out the answers that are about another security. A peer that does not know an ISIN answers with the
   * securities of the same ticker.
   *
   * @param position the import position
   * @param answers  what the peers have returned for the position, null when none has answered
   * @return the answers that can be used
   */
  public List<SecurityGtnetLookupDTO> usableAnswers(GTNetSecurityImpPos position,
      List<SecurityGtnetLookupDTO> answers) {
    if (answers == null) {
      return List.of();
    }
    return hasIsin(position)
        ? answers.stream().filter(answer -> position.getIsin().equalsIgnoreCase(answer.getIsin())).toList()
        : answers;
  }

  /**
   * Finds the local securities a position can mean.
   *
   * @param position the import position
   * @param answer   the chosen answer of a peer
   * @param idTenant the tenant of the import; private securities of other tenants are left out of the ticker search
   * @return empty when the security has to be created; more than one when the ticker is ambiguous
   */
  public List<Security> findLocal(GTNetSecurityImpPos position, SecurityGtnetLookupDTO answer, Integer idTenant) {
    if (!isBlank(answer.getIsin()) && answer.getCurrency() != null) {
      Security found = securities.findByIsinAndCurrency(answer.getIsin(), answer.getCurrency());
      if (found != null) {
        return List.of(found);
      }
    }
    if (hasIsin(position) || isBlank(answer.getTickerSymbol()) || answer.getCurrency() == null) {
      return List.of();
    }
    return securities.findByTickerSymbolAndCurrency(answer.getTickerSymbol(), answer.getCurrency()).stream()
        .filter(security -> security.getIdTenantPrivate() == null || security.getIdTenantPrivate().equals(idTenant))
        .toList();
  }

  private static boolean hasIsin(GTNetSecurityImpPos position) {
    return !isBlank(position.getIsin());
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }
}
