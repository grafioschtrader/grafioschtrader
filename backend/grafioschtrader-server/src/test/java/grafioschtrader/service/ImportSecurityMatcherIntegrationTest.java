package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.repository.TaskDataChangeJpaRepository;
import grafioschtrader.entities.GTNetSecurityImpPos;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.ImportSecurityMatcher;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.platform.TransactionImportHelper;
import grafioschtrader.repository.DividendSplitsHelper;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.TaskTypeExtended;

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
  @Autowired
  private TaskDataChangeJpaRepository tasks;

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
    TransactionImportHelper.setSecurityToImportWhenPossible(position, 1, securities);
    assertThat(position.getSecurity()).isNull();
  }

  @Test
  @DisplayName("Private securities of another tenant are neither found by a transaction import nor make one ambiguous")
  void transactionImportIgnoresForeignPrivateSecurities() {
    Integer idTenant = jdbc.queryForObject("SELECT MIN(id_tenant) FROM tenant", Integer.class);
    // Set by SQL, because GT itself clears ISIN and ticker of a private security
    List.of(b, c, d).forEach(security -> jdbc
        .update("UPDATE security SET id_tenant_private = ? WHERE id_securitycurrency = ?", idTenant, security.getId()));
    var byTicker = new ImportTransactionPos();
    byTicker.setSymbolImp(TICKER);
    byTicker.setCurrencySecurity("CHF");
    var byIsin = new ImportTransactionPos();
    byIsin.setIsin(b.getIsin());
    byIsin.setCurrencySecurity("CHF");

    TransactionImportHelper.setSecurityToImportWhenPossible(byTicker, idTenant + 1, securities);
    TransactionImportHelper.setSecurityToImportWhenPossible(byIsin, idTenant + 1, securities);
    assertThat(byTicker.getSecurity()).extracting(Security::getIsin).isEqualTo(a.getIsin());
    assertThat(byIsin.getSecurity()).isNull();

    TransactionImportHelper.setSecurityToImportWhenPossible(byIsin, idTenant, securities);
    assertThat(byIsin.getSecurity()).extracting(Security::getIsin).isEqualTo(b.getIsin());
  }

  @Test
  @DisplayName("After the import only the splits and dividends with a connector are loaded, the splits first")
  void splitsAndDividendsAreQueued() {
    a.setIdConnectorSplit("gt.datafeed.yahoo");
    a.setIdConnectorDividend("gt.datafeed.yahoo");
    b.setIdConnectorSplit("gt.datafeed.yahoo");
    // Rolled back, so that no job of the running test context picks the tasks up
    new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
      List.of(a, b, c).forEach(security -> DividendSplitsHelper.queueFirstLoad(security, true, tasks));
      em.flush();
      assertThat(queued(a)).containsExactly(TaskTypeExtended.SECURITY_SPLIT_UPDATE_FOR_SECURITY.getValue(),
          TaskTypeExtended.SECURITY_DIVIDEND_UPDATE_FOR_SECURITY.getValue());
      assertThat(queued(b)).containsExactly(TaskTypeExtended.SECURITY_SPLIT_UPDATE_FOR_SECURITY.getValue());
      assertThat(queued(c)).isEmpty();
      status.setRollbackOnly();
    });
  }

  private List<Byte> queued(Security security) {
    return jdbc.queryForList(
        "SELECT id_task FROM task_data_change WHERE id_entity = ? AND entity = 'Security' ORDER BY earliest_start_time",
        Byte.class, security.getId());
  }

  private static SecurityGtnetLookupDTO answer(String isin) {
    var answer = new SecurityGtnetLookupDTO();
    answer.setIsin(isin);
    answer.setTickerSymbol(TICKER);
    answer.setCurrency("CHF");
    return answer;
  }
}
