package grafioschtrader.connector.instrument.generic;

import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.ConnectorApiKey;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.ConnectorApiKeyJpaRepository;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.research.BraveWebSearch;
import grafioschtrader.udffill.ai.AIChatModelProvider;

/**
 * Keeps the API keys of the installation apart from the generic connectors. All keys lie in one table under the short
 * id of their provider, and the user who creates a generic connector chooses its short id as well as the address its
 * key is sent to. A short id of a programmed connector, of a language model provider or of the web search would
 * therefore hand the key of that provider to an address of the user's choice.
 */
@Service
public class GenericConnectorApiKeys {

  private final ObjectProvider<IFeedConnector> programmedConnectors;
  private final ConnectorApiKeyJpaRepository connectorApiKeyJpaRepository;

  /**
   * The key repository is lazy, because it resets the cached keys through a service that reads the generic connector
   * definitions, whose repository in turn needs this one.
   */
  public GenericConnectorApiKeys(ObjectProvider<IFeedConnector> programmedConnectors,
      @Lazy ConnectorApiKeyJpaRepository connectorApiKeyJpaRepository) {
    this.programmedConnectors = programmedConnectors;
    this.connectorApiKeyJpaRepository = connectorApiKeyJpaRepository;
  }

  /**
   * Returns the API key an administrator entered for a generic connector.
   *
   * @param def the connector definition
   * @return the key, or empty when the connector needs none, none was entered or its short id belongs to another
   *         provider. The stored id must match exactly, because the collation of the database also finds a key under a
   *         short id that differs in case or accents.
   */
  public Optional<String> findApiKey(GenericConnectorDef def) {
    if (!def.isNeedsApiKey() || def.hasAutoToken() || isReserved(def.getShortId())) {
      return Optional.empty();
    }
    return connectorApiKeyJpaRepository.findById(def.getShortId())
        .filter(key -> def.getShortId().equals(key.getIdProvider())).map(ConnectorApiKey::getApiKey);
  }

  /**
   * Refuses the short id of a new generic connector when it belongs to another provider. A key left behind by a
   * deleted generic connector blocks its short id too, except for a user who may administer the keys anyway.
   *
   * @param shortId the short id of the new definition
   * @throws DataViolationException when the short id is taken
   */
  public void checkNewShortId(String shortId) {
    if (isReserved(shortId) || !hasHigherPrivileges() && connectorApiKeyJpaRepository.existsById(shortId)) {
      throw new DataViolationException("short.id", "gt.connector.def.short.id.reserved", new Object[] { shortId });
    }
  }

  /** Whether an API key is stored under the short id, for whichever connector it was entered. */
  public boolean hasStoredKey(String shortId) {
    return connectorApiKeyJpaRepository.existsById(shortId);
  }

  /** Whether the short id belongs to a programmed connector, a language model provider or the web search. */
  public boolean isReserved(String shortId) {
    return Stream
        .of(programmedConnectors.stream().map(IFeedConnector::getShortID), AIChatModelProvider.KEY_PROVIDERS.stream(),
            Stream.of(BraveWebSearch.ID_PROVIDER))
        .flatMap(ids -> ids).anyMatch(id -> id.equalsIgnoreCase(shortId.strip()));
  }

  private static boolean hasHigherPrivileges() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return authentication != null && authentication.getDetails() instanceof User user
        && UserAccessHelper.hasHigherPrivileges(user);
  }
}
