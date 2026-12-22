package grafiosch.gnet;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.repository.GlobalparametersJpaRepository;

/**
 * Utility for resolving the TCP connection timeout for a GTNet peer. Checks the per-peer setting on GNetConfig first,
 * then falls back to the global default from GlobalParameters (g.gnet.connection.timeout).
 */
public final class GNetTimeoutHelper {

  private GNetTimeoutHelper() {
  }

  /**
   * Resolves the connection timeout in seconds for a target GTNet peer. First checks the per-peer setting, then falls
   * back to the global parameter value.
   *
   * @param targetGNet                    the remote peer (may be null)
   * @param globalparametersJpaRepository repository to read the global default from
   * @return timeout in seconds (per-peer if configured, otherwise the global default)
   */
  public static int resolveTimeout(GNet targetGNet, GlobalparametersJpaRepository globalparametersJpaRepository) {
    if (targetGNet != null) {
      GNetConfig config = targetGNet.getGnetConfig();
      if (config != null && config.getConnectionTimeout() != null) {
        return config.getConnectionTimeout();
      }
    }
    return globalparametersJpaRepository.getGNetConnectionTimeout();
  }
}
