package grafiosch.gnet.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.MessageCategory;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.repository.GlobalparametersJpaRepository;

/**
 * Guards the request-violation budget of {@link AbstractGNetMessageHandler#isBlockedByRequestViolations}. The counter
 * itself saturates at 99 in {@link GNetConfig}, so the threshold and the saturation are checked together.
 */
class AbstractGNetMessageHandlerViolationTest {

  private static final int THRESHOLD = 20;

  private final GlobalparametersJpaRepository globalparameters = mock(GlobalparametersJpaRepository.class);
  private final TestHandler handler = new TestHandler();

  AbstractGNetMessageHandlerViolationTest() {
    when(globalparameters.getMaxLimitExceededCount()).thenReturn(THRESHOLD);
    handler.globalparametersJpaRepository = globalparameters;
  }

  @Test
  void servesARemoteBelowTheThreshold() {
    assertThat(handler.isBlockedByRequestViolations(context(remoteWithViolations((byte) (THRESHOLD - 1))))).isFalse();
  }

  @Test
  void refusesARemoteThatReachedTheThreshold() {
    assertThat(handler.isBlockedByRequestViolations(context(remoteWithViolations((byte) THRESHOLD)))).isTrue();
  }

  @Test
  void keepsRefusingOnceTheCounterSaturatesAt99() {
    GNetConfig config = new GNetConfig();
    config.setRequestViolationCount((byte) 98);
    for (int i = 0; i < 5; i++) {
      config.incrementRequestViolationCount();
    }
    assertThat(config.getRequestViolationCount()).isEqualTo((byte) 99);

    GNet remote = new GNet();
    remote.setGnetConfig(config);
    assertThat(handler.isBlockedByRequestViolations(context(remote))).isTrue();
  }

  private GNet remoteWithViolations(byte violations) {
    GNetConfig config = new GNetConfig();
    config.setRequestViolationCount(violations);
    GNet remote = new GNet();
    remote.setGnetConfig(config);
    return remote;
  }

  private GNetMessageContext context(GNet remote) {
    return new GNetMessageContext(new GNet(), remote, new MessageEnvelope(), List.of(), null);
  }

  /** Minimal concrete handler; only the inherited guard is under test. */
  private static final class TestHandler extends AbstractGNetMessageHandler {

    @Override
    public GNetMessageCode getSupportedMessageCode() {
      return null;
    }

    @Override
    public MessageCategory getCategory() {
      return MessageCategory.REQUEST;
    }

    @Override
    public HandlerResult<GNetMessage, MessageEnvelope> handle(GNetMessageContext context) {
      return new HandlerResult.NoResponseNeeded<>();
    }
  }
}
