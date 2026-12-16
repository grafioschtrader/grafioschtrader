package grafioschtrader.connector.instrument.generic;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import grafiosch.entities.ConnectorApiKey;
import grafiosch.repository.ConnectorApiKeyJpaRepository;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;
import grafioschtrader.repository.SecuritycurrencyService;

/**
 * Factory service that loads all active GenericConnectorDef rows from the database at application startup, creates
 * GenericFeedConnector instances, and registers them in the SecuritycurrencyService feedConnectorbeans list so they
 * appear alongside programmed connectors. Provides a reload() method for runtime re-registration after admin changes.
 *
 * <p>
 * A reload builds all new instances first and replaces the published list with a single assignment afterwards, so a
 * reader of {@link #getRegisteredConnectors()} always sees either the complete old or the complete new set.
 */
@Service
public class GenericFeedConnectorFactory {

  private static final Logger log = LoggerFactory.getLogger(GenericFeedConnectorFactory.class);

  @Autowired
  private GenericConnectorDefJpaRepository genericConnectorDefJpaRepository;

  @Autowired
  private ConnectorApiKeyJpaRepository connectorApiKeyJpaRepository;

  @Autowired
  private List<SecuritycurrencyService<?, ?>> securitycurrencyServices;

  private volatile List<GenericFeedConnector> registeredConnectors = List.of();

  @EventListener(ApplicationReadyEvent.class)
  public void onApplicationReady() {
    reload();
  }

  /**
   * Reloads all generic connectors from the database. The new instances are built completely before they replace the
   * previous ones, both in the published list and in the connector list of each {@link SecuritycurrencyService}. Called
   * at startup and after a generic connector definition was saved, deleted, activated or deactivated.
   */
  public synchronized void reload() {
    List<GenericFeedConnector> created = createAll();
    List<GenericFeedConnector> previous = registeredConnectors;
    registeredConnectors = List.copyOf(created);
    for (SecuritycurrencyService<?, ?> service : securitycurrencyServices) {
      service.getFeedConnectors().removeAll(previous);
      service.getFeedConnectors().addAll(created);
    }
  }

  /**
   * Returns the generic connectors registered at the moment. They are added to the connector list of each
   * {@link SecuritycurrencyService} only; a bean that injects {@code List<IFeedConnector>} itself receives the
   * programmed connectors alone and has to add these.
   *
   * @return an immutable snapshot of the registered generic connectors, never a partly reloaded set
   */
  public List<IFeedConnector> getRegisteredConnectors() {
    return List.copyOf(registeredConnectors);
  }

  /**
   * Joins the programmed connectors with the generic connectors registered at the moment of each call. Used by beans
   * that inject {@code List<IFeedConnector>}, which holds the programmed connectors only, and must see generic
   * connectors activated or changed after the start.
   *
   * @param programmed the programmed connectors injected by Spring; copied once
   * @param factory    the factory, usually a lazy proxy; it is only called when the supplier is read
   * @return a supplier whose every call returns a new immutable list of all connectors
   */
  public static Supplier<List<IFeedConnector>> withRegisteredConnectors(List<IFeedConnector> programmed,
      GenericFeedConnectorFactory factory) {
    List<IFeedConnector> copy = List.copyOf(programmed);
    return () -> Stream.concat(copy.stream(), factory.getRegisteredConnectors().stream()).toList();
  }

  /**
   * Builds one connector instance per activated definition. A definition that fails is logged and skipped, so it does
   * not prevent the others from loading.
   */
  private List<GenericFeedConnector> createAll() {
    List<GenericConnectorDef> defs = genericConnectorDefJpaRepository.findByActivatedTrue();
    log.info("Loading {} active generic feed connector definitions", defs.size());
    List<GenericFeedConnector> created = new ArrayList<>();
    for (GenericConnectorDef def : defs) {
      try {
        String apiKey = null;
        if (def.isNeedsApiKey() && !def.hasAutoToken()) {
          Optional<ConnectorApiKey> keyOpt = connectorApiKeyJpaRepository.findById(def.getShortId());
          if (keyOpt.isPresent()) {
            apiKey = keyOpt.get().getApiKey();
          }
        }
        created.add(new GenericFeedConnector(def, apiKey));
        log.info("Registered generic connector: {} ({})", def.getShortId(), def.getReadableName());
      } catch (Exception e) {
        log.error("Failed to register generic connector '{}': {}", def.getShortId(), e.getMessage(), e);
      }
    }
    return created;
  }
}
