package grafioschtrader.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import grafiosch.dto.SubscriptionTypeReadableName;
import grafiosch.repository.ConnectorApiKeyJpaRepositoryImpl.IConnectorApiKeyReset;
import grafioschtrader.connector.instrument.BaseFeedApiKeyConnector;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.generic.GenericFeedConnector;
import grafioschtrader.connector.instrument.generic.GenericFeedConnectorFactory;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;
import grafioschtrader.securityaction.research.BraveWebSearch;
import grafioschtrader.types.SubscriptionType;
import grafioschtrader.udffill.ai.AIChatModelProvider;

/**
 * Service for managing API key operations and subscription types for feed connectors. Provides functionality to reset
 * connector API keys and retrieve subscription type mappings for API key-based connectors, including generic
 * connectors.
 */
@Service
public class FeedConnectorApiKeyService implements IConnectorApiKeyReset {

  /** Tells that a language model key of the installation is a fallback and that the tenants enter their own keys. */
  private static final String MODEL_KEY_NOTE = "AI_INSTANCE_KEY_NOTE";

  @Autowired(required = false)
  private List<IFeedConnector> feedConnectorbeans = new ArrayList<>();

  @Autowired
  private GenericConnectorDefJpaRepository genericConnectorDefJpaRepository;

  @Autowired(required = false)
  private GenericFeedConnectorFactory genericFeedConnectorFactory;

  @Autowired
  @Lazy
  private AIChatModelProvider aiChatModelProvider;

  @Override
  public void resetConnectorApiKey(String idProvider) {
    if (AIChatModelProvider.KEY_PROVIDERS.contains(idProvider)) {
      // The key of a language model provider: only its cached client is dropped, no feed connector is reloaded
      aiChatModelProvider.reset(idProvider);
      return;
    }
    if (BraveWebSearch.ID_PROVIDER.equals(idProvider)) {
      // The key of the web search is read for every search, no feed connector depends on it
      return;
    }
    Optional<IFeedConnector> found = feedConnectorbeans.stream().filter(fc -> fc.getShortID().equals(idProvider))
        .findFirst();
    if (found.isPresent()) {
      IFeedConnector fc = found.get();
      if (fc instanceof BaseFeedApiKeyConnector) {
        ((BaseFeedApiKeyConnector) fc).resetConnectorApiKey();
      } else if (fc instanceof GenericFeedConnector && genericFeedConnectorFactory != null) {
        genericFeedConnectorFactory.reload();
      }
    } else if (genericFeedConnectorFactory != null) {
      genericFeedConnectorFactory.reload();
    }
  }

  @Override
  public Map<String, SubscriptionTypeReadableName> getFeedSubscriptionType() {
    Map<String, SubscriptionTypeReadableName> idSubTypeMap = new HashMap<>();
    for (IFeedConnector feedConnector : feedConnectorbeans) {
      if (feedConnector instanceof BaseFeedApiKeyConnector) {
        SubscriptionTypeReadableName strn = new SubscriptionTypeReadableName(feedConnector.getReadableName());
        for (SubscriptionType subscriptionType : SubscriptionType.values()) {
          String subTypeStripped = subscriptionType.name().toLowerCase().replaceAll("_", "");
          if (subTypeStripped.startsWith(feedConnector.getShortID())) {
            strn.subscriptionTypes.add(subscriptionType);
          }
        }
        idSubTypeMap.put(feedConnector.getShortID(), strn);
      }
    }
    for (GenericConnectorDef def : genericConnectorDefJpaRepository.findByActivatedTrue()) {
      if (def.isNeedsApiKey() && !idSubTypeMap.containsKey(def.getShortId())) {
        idSubTypeMap.put(def.getShortId(), new SubscriptionTypeReadableName(def.getReadableName()));
      }
    }
    // The keys of the language model providers of the user-defined field fill have no subscription levels
    AIChatModelProvider.PROVIDERS.stream().filter(AIChatModelProvider.KEY_PROVIDERS::contains)
        .forEach(provider -> idSubTypeMap.put(provider,
            new SubscriptionTypeReadableName(AIChatModelProvider.PROVIDER_NAMES.get(provider), MODEL_KEY_NOTE)));
    idSubTypeMap.put(BraveWebSearch.ID_PROVIDER, new SubscriptionTypeReadableName(BraveWebSearch.READABLE_NAME));
    return idSubTypeMap;
  }
}
