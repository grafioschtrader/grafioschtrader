package grafioschtrader.rest;

import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import grafioschtrader.repository.GenericConnectorEndpointJpaRepository;

/**
 * Marks an endpoint of a generic connector as one that has delivered data, for the two-peer GTNet application suite. It
 * exists only under the e2e-gtnet profile. Only such an endpoint is offered to a peer, no request can set the mark, and
 * a test must not depend on the server of a price provider.
 */
@Profile("e2e-gtnet")
@RestController
@RequestMapping("/api/gtnet-peer-test/genericconnector")
@PreAuthorize("hasRole('ADMIN')")
public class GTNetPeerTestConnectorResource {

  private final GenericConnectorEndpointJpaRepository genericConnectorEndpointJpaRepository;

  public GTNetPeerTestConnectorResource(GenericConnectorEndpointJpaRepository genericConnectorEndpointJpaRepository) {
    this.genericConnectorEndpointJpaRepository = genericConnectorEndpointJpaRepository;
  }

  /**
   * Marks one endpoint through the same update a successful download uses.
   *
   * @return the number of changed endpoints, 0 or 1
   */
  @PostMapping("/{idGenericConnector}/used/{feedSupport}/{instrumentType}")
  public int markUsed(@PathVariable Integer idGenericConnector, @PathVariable String feedSupport,
      @PathVariable String instrumentType) {
    return genericConnectorEndpointJpaRepository.markEndpointUsedSuccessfully(idGenericConnector, feedSupport,
        instrumentType);
  }
}
