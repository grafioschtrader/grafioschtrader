package grafioschtrader.mcp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import grafiosch.entities.User;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult;
import grafioschtrader.connector.instrument.generic.ConnectorDraft;
import grafioschtrader.connector.instrument.generic.ConnectorDraftCheckService;
import grafioschtrader.connector.instrument.generic.ConnectorDraftException;
import grafioschtrader.connector.instrument.generic.ConnectorDraftReader;
import grafioschtrader.connector.instrument.generic.ConnectorDraftService;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;

/** Does the work of {@link GTMcpConnectorTools} and translates its refusals into the error codes of the MCP server. */
@Service
@ConditionalOnProperty(prefix = "gt.use", name = "mcp", havingValue = "true")
public class McpConnectorToolService {

  private final GenericConnectorDefJpaRepository connectorDefs;
  private final ObjectProvider<IFeedConnector> programmedConnectors;
  private final ConnectorDraftCheckService checkService;
  private final ConnectorDraftService draftService;

  public McpConnectorToolService(GenericConnectorDefJpaRepository connectorDefs,
      ObjectProvider<IFeedConnector> programmedConnectors, ConnectorDraftCheckService checkService,
      ConnectorDraftService draftService) {
    this.connectorDefs = connectorDefs;
    this.programmedConnectors = programmedConnectors;
    this.checkService = checkService;
    this.draftService = draftService;
  }

  /** An endpoint of an existing connector. */
  public record EndpointInfo(String feedSupport, String instrumentType, String responseFormat) {
  }

  /**
   * An existing generic connector without its headers, token configuration and creator.
   *
   * @param changeable whether the current user may still change it by a draft
   */
  public record GenericConnectorInfo(String shortId, String name, String domainUrl, boolean activated,
      boolean changeable, boolean needsApiKey, List<String> supportedCategories, String geoRestrictions,
      List<EndpointInfo> endpoints) {
  }

  /** A connector that is part of the program. */
  public record BuiltInConnectorInfo(String shortId, String name) {
  }

  /** All connectors of the installation. */
  public record ConnectorList(List<GenericConnectorInfo> genericConnectors,
      List<BuiltInConnectorInfo> builtInConnectors) implements McpToolExecutor.RowCount {
    @Override
    public int rowCount() {
      return genericConnectors.size() + builtInConnectors.size();
    }
  }

  /** A saved draft and what remains to be done before it loads prices. */
  public record SavedDraft(Integer idGenericConnector, String shortId, String name, boolean activated,
      List<String> nextSteps) {
  }

  ConnectorList listGenericConnectors() {
    User user = currentUser();
    return new ConnectorList(
        connectorDefs.findAll().stream().sorted(Comparator.comparing(GenericConnectorDef::getShortId))
            .map(def -> info(def, draftService.isChangeable(def, user))).toList(),
        programmedConnectors.stream()
            .map(connector -> new BuiltInConnectorInfo(connector.getShortID(), connector.getReadableName()))
            .sorted(Comparator.comparing(BuiltInConnectorInfo::shortId)).toList());
  }

  private static GenericConnectorInfo info(GenericConnectorDef def, boolean changeable) {
    return new GenericConnectorInfo(def.getShortId(), def.getReadableName(), def.getDomainUrl(), def.isActivated(),
        changeable, def.isNeedsApiKey(),
        def.getSupportedCategories() == null ? List.of()
            : Arrays.asList(def.getSupportedCategories().split("\\s*,\\s*")),
        def.getGeoRestrictions(),
        def.getEndpoints().stream().map(endpoint -> new EndpointInfo(endpoint.getFeedSupport(),
            endpoint.getInstrumentType(), endpoint.getResponseFormat().name())).toList());
  }

  /**
   * Checks a draft for the current user. A user whose tenant is read-only at the moment is refused before anything
   * else, because their token can be older than that state.
   *
   * @param draft    the draft as the client sent it
   * @param testCase the instruments to try as the client sent them, null for none
   */
  ConnectorCheckResult checkGenericConnector(Map<String, Object> draft, Map<String, Object> testCase) {
    User user = requireWritable();
    try {
      return checkService.check(ConnectorDraftReader.readDraft(draft), ConnectorDraftReader.readTestCase(testCase),
          user);
    } catch (ConnectorDraftException e) {
      throw toToolException(e);
    } catch (LimitEntityTransactionException e) {
      throw new McpToolException(McpErrorCode.DOMAIN_ERROR, "gt.connector.draft.budget",
          e.limitEntityTransactionError.limit);
    }
  }

  /**
   * Saves a draft as an inactive connector of the current user.
   *
   * @param draft the draft as the client sent it
   */
  SavedDraft createGenericConnectorDraft(Map<String, Object> draft) throws Exception {
    User user = requireWritable();
    try {
      return savedDraft(draftService.save(ConnectorDraftReader.readDraft(draft), user));
    } catch (ConnectorDraftException e) {
      throw toToolException(e);
    }
  }

  /**
   * Returns a connector of the current user as a draft.
   *
   * @param shortId the short id of a connector the user can still change
   */
  ConnectorDraft getGenericConnectorDraft(String shortId) {
    try {
      return draftService.read(shortId, currentUser());
    } catch (ConnectorDraftException e) {
      throw toToolException(e);
    }
  }

  /**
   * Replaces an inactive connector of the current user by a draft.
   *
   * @param draft the complete draft as the client sent it
   */
  SavedDraft updateGenericConnectorDraft(Map<String, Object> draft) throws Exception {
    User user = requireWritable();
    try {
      return savedDraft(draftService.update(ConnectorDraftReader.readDraft(draft), user));
    } catch (ConnectorDraftException e) {
      throw toToolException(e);
    }
  }

  private static SavedDraft savedDraft(GenericConnectorDef saved) {
    return new SavedDraft(saved.getIdGenericConnector(), saved.getShortId(), saved.getReadableName(),
        saved.isActivated(), nextSteps(saved));
  }

  private static List<String> nextSteps(GenericConnectorDef saved) {
    List<String> steps = new ArrayList<>();
    steps.add("The user reviews the connector in GT under Base data, generic connectors.");
    steps.add("""
        The user clarifies the terms of use of the provider. The prices may be sent over GTNet only if the \
        terms allow it; a new connector has this switched off.""");
    if (saved.isNeedsApiKey()) {
      steps.add("An administrator enters the API key in GT. The key never belongs in this conversation.");
    }
    steps.add("An administrator activates the connector. Before that no instrument can use it.");
    return steps;
  }

  /** The current user, unless their tenant is read-only at the moment; also for the tools that save templates. */
  static User requireWritable() {
    User user = currentUser();
    if (user.isHomeTenantReadOnly() || user.isTenantAccessReadOnly()) {
      throw new McpToolException(McpErrorCode.DOMAIN_ERROR, "gt.mcp.tenant.read.only");
    }
    return user;
  }

  private static User currentUser() {
    return (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
  }

  /** Translates what is wrong with a draft, also for the drafts of other tools. */
  static McpToolException toToolException(ConnectorDraftException e) {
    McpErrorCode code = switch (e.getReason()) {
    case INVALID -> McpErrorCode.INVALID_ARGUMENT;
    case NOT_VISIBLE -> McpErrorCode.NOT_OWNED;
    case BUSY -> McpErrorCode.BUSY;
    };
    McpToolException toolException = new McpToolException(code, e.getMessageKey(), e.getMessageArgs());
    return e.getPath() == null ? toolException : toolException.with("parameter", e.getPath());
  }
}
