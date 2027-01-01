package grafioschtrader.gtnet;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
import grafioschtrader.connector.instrument.generic.GenericFeedConnector;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.repository.SecurityJpaRepository;

/**
 * Finds the connector of this instance that corresponds to one a peer names. The definition of this instance decides: a
 * generic connector is configured per installation, so the same id can stand for another data source. It corresponds
 * only when the peer states the same domain and URL pattern and the connector serves the use for securities.
 */
@Component
public class PeerConnectorMatcher {

  private static final Logger log = LoggerFactory.getLogger(PeerConnectorMatcher.class);

  /** Instrument type of an endpoint for securities; a peer names its connectors for these only. */
  private static final String INSTRUMENT_TYPE_SECURITY = "SECURITY";

  private final SecurityJpaRepository securityJpaRepository;

  public PeerConnectorMatcher(SecurityJpaRepository securityJpaRepository) {
    this.securityJpaRepository = securityJpaRepository;
  }

  /**
   * Finds the corresponding connector.
   *
   * @param family          the connector id of the peer without its prefix
   * @param domainUrl       the domain of a generic connector of the peer, null for a built-in one
   * @param regexUrlPattern the URL pattern of a generic connector of the peer, null when it has none
   * @param feedSupport     what the peer uses it for
   * @return the id of the connector here, empty when there is none
   */
  public Optional<String> match(String family, String domainUrl, String regexUrlPattern, FeedSupport feedSupport) {
    if (family == null || family.isBlank()) {
      return Optional.empty();
    }
    String id = BaseFeedConnector.ID_PREFIX + family;
    return securityJpaRepository.getFeedConnectors().stream().filter(connector -> connector.getID().equals(id))
        .filter(connector -> isSame(connector, domainUrl, regexUrlPattern, feedSupport)).findFirst()
        .map(IFeedConnector::getID);
  }

  private static boolean isSame(IFeedConnector connector, String domainUrl, String regexUrlPattern,
      FeedSupport feedSupport) {
    if (!(connector instanceof GenericFeedConnector generic)) {
      return domainUrl == null;
    }
    GenericConnectorDef local = generic.getConnectorDef();
    List<GenericConnectorEndpoint> endpoints = local.getEndpoints();
    boolean same = domainUrl != null && Objects.equals(domainUrl, local.getDomainUrl())
        && Objects.equals(regexUrlPattern, local.getRegexUrlPattern()) && endpoints != null
        && endpoints.stream().anyMatch(endpoint -> feedSupport.name().equals(endpoint.getFeedSupport())
            && INSTRUMENT_TYPE_SECURITY.equals(endpoint.getInstrumentType()));
    if (!same) {
      log.debug("Generic connector {} is configured differently here or lacks {} for securities: domain [{}] and [{}], "
          + "pattern [{}] and [{}]", generic.getID(), feedSupport, domainUrl, local.getDomainUrl(), regexUrlPattern,
          local.getRegexUrlPattern());
    }
    return same;
  }
}
