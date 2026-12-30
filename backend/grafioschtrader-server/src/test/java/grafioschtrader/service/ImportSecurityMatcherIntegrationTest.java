package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import grafioschtrader.entities.GTNetSecurityImpPos;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.ImportSecurityMatcher;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.platform.TransactionImportHelper;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;

/**
 * The securities of the test base replaced each other and share the ticker, as DuPont did when an import skipped it.
 */
@GTIntegrationTestContext
class ImportSecurityMatcherIntegrationTest extends SecurityActionHintTestBase {

  private static final String TICKER = "HINT";
  private static final String UNKNOWN_ISIN = isin("CH998765489");

  @Autowired
  private ImportSecurityMatcher matcher;
  @Autowired
  private SecurityJpaRepository securities;

  @Test
  @DisplayName("A position with an ISIN is never matched by its ticker, neither locally nor at a peer")
  void isinAloneCounts() {
    var position = new GTNetSecurityImpPos(1, UNKNOWN_ISIN, TICKER, "CHF");
    var right = answer(UNKNOWN_ISIN);
    assertThat(matcher.usableAnswers(position, List.of(answer(a.getIsin()), right))).containsExactly(right);
    assertThat(matcher.usableAnswers(position, null)).isEmpty();
    assertThat(matcher.findLocal(position, right, 1)).isEmpty();
    assertThat(matcher.findLocal(new GTNetSecurityImpPos(1, b.getIsin(), TICKER, "CHF"), answer(b.getIsin()), 1))
        .extracting(Security::getIsin).containsExactly(b.getIsin());
  }

  @Test
  @DisplayName("Without an ISIN the ticker counts; all public securities that share it are returned")
  void tickerWithoutIsin() {
    var position = new GTNetSecurityImpPos(1, null, TICKER, "CHF");
    assertThat(matcher.findLocal(position, answer(UNKNOWN_ISIN), 1)).extracting(Security::getIsin).contains(a.getIsin(),
        b.getIsin(), c.getIsin(), d.getIsin());
    Integer idTenant = jdbc.queryForObject("SELECT MIN(id_tenant) FROM tenant", Integer.class);
    jdbc.update("UPDATE security SET id_tenant_private = ? WHERE id_securitycurrency = ?", idTenant, a.getId());
    assertThat(matcher.findLocal(position, answer(UNKNOWN_ISIN), idTenant + 1)).extracting(Security::getIsin)
        .doesNotContain(a.getIsin()).contains(b.getIsin());
  }

  @Test
  @DisplayName("A transaction import leaves the security open when several share the ticker")
  void transactionImportWithAmbiguousTicker() {
    var position = new ImportTransactionPos();
    position.setSymbolImp(TICKER + ":xswx");
    position.setCurrencySecurity("CHF");
    TransactionImportHelper.setSecurityToImportWhenPossible(position, securities);
    assertThat(position.getSecurity()).isNull();
  }

  private static SecurityGtnetLookupDTO answer(String isin) {
    var answer = new SecurityGtnetLookupDTO();
    answer.setIsin(isin);
    answer.setTickerSymbol(TICKER);
    answer.setCurrency("CHF");
    return answer;
  }
}
