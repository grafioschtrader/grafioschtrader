package grafioschtrader.connector.instrument.generic;

import static grafioschtrader.connector.instrument.generic.ConnectorDraftException.invalid;

import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;

import grafiosch.entities.User;
import grafioschtrader.connector.instrument.IFeedConnector.AssetclassCategory;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.Endpoint;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.Feed;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.FieldMapping;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.HttpHeader;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.InstrumentType;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.GenericConnectorFieldMapping;

/**
 * A stored connector seen as a draft: who may still replace it, and how it reads in the form a draft has.
 *
 * <p>
 * A connector counts as a draft as long as nobody depends on it: it is inactive and has never delivered a price. Only
 * its creator may then replace it, also when another user has extended editing rights, because an assistant acts for
 * one person.
 * </p>
 */
final class StoredConnectorDraft {

  private StoredConnectorDraft() {
  }

  /** Whether the user may replace the connector by a draft, see {@link #requireChangeable}. */
  static boolean isChangeable(GenericConnectorDef def, User user) {
    try {
      requireChangeable(def, user);
      return true;
    } catch (ConnectorDraftException _) {
      return false;
    }
  }

  /**
   * Refuses a connector that is no draft of the user any more, or that uses a setting a draft does not know. Such a
   * setting would be lost without notice when the draft replaces the connector.
   *
   * @throws ConnectorDraftException with the reason
   */
  static void requireChangeable(GenericConnectorDef def, User user) {
    if (!user.getIdUser().equals(def.getCreatedBy())) {
      throw invalid("shortId", "gt.connector.draft.not.own", def.getShortId());
    }
    if (def.isActivated() || def.getEndpoints().stream().anyMatch(GenericConnectorEndpoint::isEverUsedSuccessfully)) {
      throw invalid("shortId", "gt.connector.draft.in.use", def.getShortId());
    }
    requireExpressible(def);
  }

  /**
   * Refuses a connector that uses a setting a draft does not know, for example a token configuration or a cookie.
   *
   * @throws ConnectorDraftException when the draft of this connector would not be the whole connector
   */
  static void requireExpressible(GenericConnectorDef def) {
    if (def.hasAutoToken() || !def.getEndpoints().stream().allMatch(StoredConnectorDraft::isExpressible)
        || !headersAllowed(def)) {
      throw invalid("shortId", "gt.connector.draft.other.settings", def.getShortId());
    }
  }

  /**
   * The domain URL stays as it is, like in the user interface: an API key belongs to the short id, and a new address
   * would receive the key an administrator entered for the old one.
   */
  static void requireSameDomain(GenericConnectorDef stored, GenericConnectorDef changed) {
    if (!stored.getDomainUrl().equals(changed.getDomainUrl())) {
      throw invalid("domainUrl", "gt.connector.draft.domain.fixed", stored.getDomainUrl());
    }
  }

  /** Whether pagination is switched on does not matter: loading prices pages by {@code maxDataPoints} alone. */
  private static boolean isExpressible(GenericConnectorEndpoint endpoint) {
    return Arrays.stream(Feed.values()).anyMatch(feed -> feed.name().equals(endpoint.getFeedSupport()))
        && "GET".equals(endpoint.getHttpMethod());
  }

  /** A header a draft may not contain, such as a cookie, is a secret and is not handed to an assistant either. */
  private static boolean headersAllowed(GenericConnectorDef def) {
    try {
      for (HttpHeader header : headers(def)) {
        ConnectorDraftValidator.checkHeader(def, header, "httpHeaders");
      }
      return true;
    } catch (ConnectorDraftException _) {
      return false;
    }
  }

  /** The connector in the form of a draft; saving it unchanged leaves the connector as it is. */
  static ConnectorDraft toDraft(GenericConnectorDef def) {
    return new ConnectorDraft(def.getShortId(), def.getReadableName(), def.getDomainUrl(),
        def.getDescriptionNLS() == null ? null : new TreeMap<>(def.getDescriptionNLS().getMap()), def.isNeedsApiKey(),
        def.getRateLimitType(), toInteger(def.getRateLimitRequests()), toInteger(def.getRateLimitPeriodSec()),
        toInteger(def.getRateLimitConcurrent()), def.getIntradayDelaySeconds(), def.getRegexUrlPattern(),
        def.isNeedHistoryGapFiller(), def.isGbxDividerEnabled(), categories(def.getSupportedCategories()),
        def.getGeoRestrictions(), headers(def),
        def.getEndpoints().stream().map(StoredConnectorDraft::toDraft).toList());
  }

  private static List<HttpHeader> headers(GenericConnectorDef def) {
    return def.getHttpHeaders() == null ? List.of()
        : def.getHttpHeaders().stream().map(header -> new HttpHeader(header.getHeaderName(), header.getHeaderValue()))
            .toList();
  }

  private static List<AssetclassCategory> categories(String names) {
    return names == null || names.isBlank() ? null
        : Arrays.stream(names.strip().split("\\s*,\\s*")).map(AssetclassCategory::valueOf).toList();
  }

  private static Endpoint toDraft(GenericConnectorEndpoint endpoint) {
    return new Endpoint(Feed.valueOf(endpoint.getFeedSupport()), InstrumentType.valueOf(endpoint.getInstrumentType()),
        endpoint.getUrlTemplate(), endpoint.getResponseFormat(), endpoint.getNumberFormat(),
        endpoint.getDateFormatType(), endpoint.getDateFormatPattern(), endpoint.getJsonDataStructure(),
        endpoint.getJsonDataPath(), endpoint.getJsonColumnNamesPath(), endpoint.getJsonStatusPath(),
        endpoint.getJsonStatusOkValue(), endpoint.getCsvDelimiter(), toInteger(endpoint.getCsvSkipHeaderLines()),
        endpoint.getHtmlCssSelector(), endpoint.getHtmlExtractMode(), endpoint.getHtmlTextCleanup(),
        endpoint.getHtmlExtractRegex(), endpoint.getHtmlSplitDelimiter(), endpoint.getTickerBuildStrategy(),
        endpoint.getCurrencyPairSeparator(), endpoint.getCurrencyPairSuffix(), endpoint.isTickerUppercase(),
        endpoint.getUrlExtensionTemplate(), endpoint.getMaxDataPoints(), List.copyOf(endpoint.getEndpointOptions()),
        endpoint.getFieldMappings() == null ? List.of()
            : endpoint.getFieldMappings().stream().map(StoredConnectorDraft::toDraft).toList());
  }

  private static FieldMapping toDraft(GenericConnectorFieldMapping mapping) {
    return new FieldMapping(mapping.getTargetField(), mapping.getSourceExpression(),
        toInteger(mapping.getCsvColumnIndex()), mapping.getDividerExpression(), mapping.isRequired());
  }

  private static Integer toInteger(Number value) {
    return value == null ? null : value.intValue();
  }
}
