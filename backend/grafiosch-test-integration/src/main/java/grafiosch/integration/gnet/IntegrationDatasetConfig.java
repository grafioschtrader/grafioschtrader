package grafiosch.integration.gnet;

import java.util.List;
import java.util.function.Function;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import grafiosch.gnet.dataset.GNetDataset;
import grafiosch.gnet.dataset.GNetDatasetAnswer;
import grafiosch.gnet.dataset.IGNetDatasetProvider;
import grafiosch.integration.gnet.IntegrationDatasets.EchoAnswerV1;
import grafiosch.integration.gnet.IntegrationDatasets.EchoAnswerV2;
import grafiosch.integration.gnet.IntegrationDatasets.EchoQuery;
import grafiosch.integration.gnet.IntegrationDatasets.EchoRow;

/**
 * Supplies the synthetic datasets for the tests of the exchange. A developer or production start never announces them.
 */
@Configuration
@Profile({ "e2e", "test" })
public class IntegrationDatasetConfig {

  @Bean
  IGNetDatasetProvider<EchoQuery, EchoAnswerV1> echoV1Provider() {
    return echo(IntegrationDatasets.ECHO_V1, IntegrationDatasetConfig::answerV1);
  }

  @Bean
  IGNetDatasetProvider<EchoQuery, EchoAnswerV2> echoV2Provider() {
    return echo(IntegrationDatasets.ECHO_V2, query -> new EchoAnswerV2(
        query.keys().stream().map(key -> new EchoRow(key, text(key, query.textLength()))).toList()));
  }

  @Bean
  IGNetDatasetProvider<EchoQuery, EchoAnswerV1> openEchoProvider() {
    return echo(IntegrationDatasets.OPEN_ECHO, IntegrationDatasetConfig::answerV1);
  }

  @Bean
  IGNetDatasetProvider<EchoQuery, EchoAnswerV1> manualEchoProvider() {
    return echo(IntegrationDatasets.MANUAL_ECHO, IntegrationDatasetConfig::answerV1);
  }

  private static EchoAnswerV1 answerV1(EchoQuery query) {
    return new EchoAnswerV1(query.keys().stream().map(key -> text(key, query.textLength())).toList());
  }

  /** The key, filled up to the wanted number of characters with one that takes two bytes in UTF-8. */
  private static String text(String key, int length) {
    return key + "\u00e4".repeat(Math.max(0, length - key.length()));
  }

  private static <R> IGNetDatasetProvider<EchoQuery, R> echo(GNetDataset<EchoQuery, R> dataset,
      Function<EchoQuery, R> answer) {
    return new IGNetDatasetProvider<>() {
      @Override
      public GNetDataset<EchoQuery, R> dataset() {
        return dataset;
      }

      @Override
      public int entryCount(EchoQuery query) {
        return query.keys().size();
      }

      @Override
      public GNetDatasetAnswer<R> answer(EchoQuery query) {
        List<String> keys = query.keys();
        return new GNetDatasetAnswer<>(answer.apply(query), keys.size(), keys.size());
      }
    };
  }
}
