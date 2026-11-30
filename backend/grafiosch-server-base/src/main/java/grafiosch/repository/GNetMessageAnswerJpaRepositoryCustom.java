package grafiosch.repository;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.GNetMessageAnswer;
import grafiosch.gnet.m2m.model.MessageEnvelope;

public interface GNetMessageAnswerJpaRepositoryCustom extends BaseRepositoryCustom<GNetMessageAnswer> {
  GNetMessage getMessageAnswerBy(GNet myGNet, GNet remoteGNet, MessageEnvelope meRequest);

}
