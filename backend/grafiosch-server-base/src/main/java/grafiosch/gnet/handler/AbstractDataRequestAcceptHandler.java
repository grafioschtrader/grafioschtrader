package grafiosch.gnet.handler;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetEntity;
import grafiosch.gnet.GNetServerStateTypes;
import grafiosch.gnet.IExchangeKindType;

/**
 * Abstract base class for handling data request accept response messages.
 *
 * <p>
 * The entity kinds of the request being accepted come from {@link AbstractDataResponseHandler}; what is added here is
 * the state an acceptance leaves behind — the grant that authorises the exchange from now on.
 * </p>
 */
public abstract class AbstractDataRequestAcceptHandler extends AbstractDataResponseHandler {

  /**
   * Updates a GNetEntity to add RECEIVE capability for the specified entity kind. When they accept our request, we will
   * RECEIVE data from them.
   *
   * @param remoteGNet the remote GTNet
   * @param kind        the entity kind to update
   */
  protected void updateEntityForReceive(GNet remoteGNet, IExchangeKindType kind) {
    GNetEntity entity = remoteGNet.getOrCreateEntityByKind(kind.getValue());
    entity.setServerState(GNetServerStateTypes.SS_OPEN);
    grantService.grant(entity);
  }
}
