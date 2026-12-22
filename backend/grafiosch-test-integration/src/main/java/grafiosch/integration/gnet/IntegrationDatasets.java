package grafiosch.integration.gnet;

import java.util.List;

import grafiosch.gnet.dataset.GNetDataset;

/**
 * Synthetic datasets of the reusable host. They are the reference for an application that adds one: a contract constant
 * and two payload records per version. {@link IntegrationDatasetConfig} supplies them.
 */
public final class IntegrationDatasets {

  /** Question of every synthetic dataset: the entries to answer and the size of the text each of them gets. */
  public record EchoQuery(List<String> keys, int textLength) {
  }

  /** First version of the answer, one text per key. */
  public record EchoAnswerV1(List<String> values) {
  }

  /** One row of the second version. */
  public record EchoRow(String key, String value) {
  }

  /** Second version of the answer. The rows name their key, which the first version left to the order. */
  public record EchoAnswerV2(List<EchoRow> rows) {
  }

  /** Needs an agreement, version 1. */
  public static final GNetDataset<EchoQuery, EchoAnswerV1> ECHO_V1 = new GNetDataset<>("integration-echo", 1,
      IntegrationExchangeKindType.INTEGRATION_STREAM, EchoQuery.class, EchoAnswerV1.class);

  /** Needs an agreement, version 2. */
  public static final GNetDataset<EchoQuery, EchoAnswerV2> ECHO_V2 = new GNetDataset<>("integration-echo", 2,
      IntegrationExchangeKindType.INTEGRATION_STREAM, EchoQuery.class, EchoAnswerV2.class);

  /** Belongs to the kind without an agreement. */
  public static final GNetDataset<EchoQuery, EchoAnswerV1> OPEN_ECHO = new GNetDataset<>("integration-open-echo", 1,
      IntegrationExchangeKindType.INTEGRATION_LOOKUP, EchoQuery.class, EchoAnswerV1.class);

  /** Belongs to the kind an administrator has to open. */
  public static final GNetDataset<EchoQuery, EchoAnswerV1> MANUAL_ECHO = new GNetDataset<>("integration-manual-echo", 1,
      IntegrationExchangeKindType.INTEGRATION_MANUAL, EchoQuery.class, EchoAnswerV1.class);

  private IntegrationDatasets() {
  }
}
