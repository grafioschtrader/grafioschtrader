package grafiosch.gnet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClientException;

import grafiosch.exceptions.DataViolationException;
import grafiosch.m2m.client.BaseDataClient;

/**
 * Probes remote URLs over HTTP to verify reachability and to prove whether a URL leads back to this running instance.
 *
 * <p>
 * Kept separate from {@link GNetInstanceIdentity} so the cryptographic challenge/answer logic stays free of HTTP client
 * dependencies and remains pure unit-testable, while both entity persistence ({@code saveOnlyAttributes}) and GTNet
 * config import ({@link GNetConfigTransferService}) share the same probe.
 * </p>
 */
@Service
public class GNetInstanceProbeService {

  private static final Logger log = LoggerFactory.getLogger(GNetInstanceProbeService.class);

  private final BaseDataClient baseDataClient;
  private final GNetInstanceIdentity instanceIdentity;

  public GNetInstanceProbeService(BaseDataClient baseDataClient, GNetInstanceIdentity instanceIdentity) {
    this.baseDataClient = baseDataClient;
    this.instanceIdentity = instanceIdentity;
  }

  /**
   * Refuses the very first entry when its URL cannot be reached from this server. The first entry is normally the own
   * one, and the call goes out through the public address exactly as a peer's would, so a failure here means that GTNet
   * could not work with this URL either.
   *
   * @param domainName        the URL of the entry being saved
   * @param connectionTimeout connection and response timeout in seconds
   * @throws DataViolationException with the cause of the failure, instead of a bare network exception
   */
  public void validateReachable(String domainName, int connectionTimeout) {
    try {
      baseDataClient.getActuatorInfo(domainName, connectionTimeout);
    } catch (WebClientException e) {
      log.warn("GTNet URL {} is not reachable from this server", domainName, e);
      throw new DataViolationException("g.net", "g.gtnet.url.unreachable",
          new Object[] { domainName, e.getMostSpecificCause().getMessage() });
    }
  }

  /**
   * Finds out whether a URL leads back to this running instance by sending it the challenge of
   * {@link GNetInstanceIdentity}. Comparing the resolved address with the local network interfaces cannot answer this:
   * behind NAT, inside a container or behind a reverse proxy the public address is on no local interface, and two
   * instances on one host share the address and differ only in the port.
   *
   * @param domainName        the URL to ask
   * @param connectionTimeout connection and response timeout in seconds
   * @return true when this instance answered; false when another server answered, none did, or the URL is malformed
   */
  public boolean isThisInstance(String domainName, int connectionTimeout) {
    if (domainName == null || domainName.isBlank()) {
      return false;
    }
    String challenge = instanceIdentity.newChallenge();
    try {
      return instanceIdentity.isOwnAnswer(challenge,
          baseDataClient.getIdentityAnswer(domainName, challenge, connectionTimeout));
    } catch (WebClientException | IllegalArgumentException e) {
      log.debug("GTNet URL {} did not prove to be this instance: {}", domainName, e.getMessage());
      return false;
    }
  }
}
