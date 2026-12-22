package grafiosch.gnet.peer;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;

/** Client-only protocol suite for the two backend processes owned by {@code e2eTest --gtnet}. */
@Suite
@SelectClasses({ GNetPeerProtocolTest.class, GNetPeerAuthenticatedProtocolTest.class, GNetPeerPingMetadataTest.class,
    GNetPeerHandshakeWireTest.class, GNetPeerEnvelopeLimitTest.class, GNetPeerIdempotencyTest.class,
    GNetPeerResponseRuleTest.class, GNetPeerDailyRequestLimitTest.class, GNetPeerFutureDeliveryTest.class,
    GNetPeerDatasetTest.class })
public class GNetLibraryPeerTestSuite {
}
