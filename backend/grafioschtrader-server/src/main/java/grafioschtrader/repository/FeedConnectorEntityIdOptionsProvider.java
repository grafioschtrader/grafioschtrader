package grafioschtrader.repository;

import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import grafiosch.dto.TaskDataChangeFormConstraints;
import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.repository.EntityIdOptionsProvider;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.generic.GenericFeedConnectorFactory;

/**
 * Provider that adds feed connector options to task form constraints. This allows users to select a connector by name
 * instead of having to know its numeric ID (hashCode). Activated generic connectors are offered as well.
 */
@Component
public class FeedConnectorEntityIdOptionsProvider implements EntityIdOptionsProvider {

  private final Supplier<List<IFeedConnector>> feedConnectors;

  /**
   * @param programmedConnectors        the connectors injected by Spring
   * @param genericFeedConnectorFactory source of the generic connectors; lazy, because the factory reaches the
   *                                    instrument services
   */
  public FeedConnectorEntityIdOptionsProvider(List<IFeedConnector> programmedConnectors,
      @Lazy GenericFeedConnectorFactory genericFeedConnectorFactory) {
    this.feedConnectors = GenericFeedConnectorFactory.withRegisteredConnectors(programmedConnectors,
        genericFeedConnectorFactory);
  }

  @Override
  public void addEntityIdOptions(TaskDataChangeFormConstraints constraints) {
    List<ValueKeyHtmlSelectOptions> connectorOptions = feedConnectors.get().stream()
        .map(fc -> new ValueKeyHtmlSelectOptions(String.valueOf(fc.getIdNumber()), fc.getReadableName()))
        .sorted(Comparator.comparing(o -> o.value)).collect(Collectors.toList());
    constraints.putSharedOptions(IFeedConnector.class.getSimpleName(), connectorOptions);
  }
}
