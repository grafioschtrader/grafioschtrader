package grafioschtrader.connector.instrument.generic;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.finnhub.FinnhubConnector;
import grafioschtrader.entities.GenericConnectorDef;

/**
 * The short ids whose API key belongs to another provider. The repository is absent on purpose: such a short id must be
 * refused before any key is read.
 */
class GenericConnectorApiKeysTest {

  @ParameterizedTest
  @ValueSource(strings = { "finnhub", "FinnHub", "finnhub ", "anthropic", "openai", "gemini", "brave-search" })
  @DisplayName("A generic connector neither takes the short id of another provider nor receives its key")
  void reservedShortId(String shortId) {
    var beans = new StaticListableBeanFactory();
    beans.addBean("finnhub", new FinnhubConnector());
    var keys = new GenericConnectorApiKeys(beans.getBeanProvider(IFeedConnector.class), null);
    var def = new GenericConnectorDef();
    def.setShortId(shortId);
    def.setNeedsApiKey(true);

    assertThrows(DataViolationException.class, () -> keys.checkNewShortId(shortId));
    assertTrue(keys.findApiKey(def).isEmpty());
  }
}
