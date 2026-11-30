package grafiosch.gnet.handler;

import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.GNetMessageCodeRegistry;
import grafiosch.repository.GlobalparametersJpaRepository;

/** Default response-resolver configuration shared by every Grafiosch host. */
@Component
public class DefaultGNetResponseResolverConfig implements GNetResponseResolverConfig {

  private final GNetMessageCodeRegistry messageCodeRegistry;
  private final GlobalparametersJpaRepository globalparametersJpaRepository;

  public DefaultGNetResponseResolverConfig(GNetMessageCodeRegistry messageCodeRegistry,
      GlobalparametersJpaRepository globalparametersJpaRepository) {
    this.messageCodeRegistry = messageCodeRegistry;
    this.globalparametersJpaRepository = globalparametersJpaRepository;
  }

  @Override
  public GNetMessageCode lookupMessageCode(byte codeValue) {
    return messageCodeRegistry.getByValue(codeValue);
  }

  @Override
  public boolean isValidResponse(byte requestCodeValue, byte responseCodeValue) {
    return messageCodeRegistry.isValidResponse(requestCodeValue, responseCodeValue);
  }

  @Override
  public Integer getMyGNetEntryId() {
    return globalparametersJpaRepository.getGNetMyEntryID();
  }

  @Override
  public Short getMaxLimitForEntityKind(GNet gnet, byte entityKindValue) {
    return gnet.getEntityByKind(entityKindValue).map(entity -> entity.getMaxLimit()).orElse(null);
  }
}
