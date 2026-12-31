package grafioschtrader.connector.instrument.generic;

import static grafioschtrader.connector.instrument.generic.ConnectorDraftException.invalid;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.Endpoint;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.FieldMapping;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.HttpHeader;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Connector;
import grafioschtrader.types.GTNetDefinitionState;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the exchange of connector definitions between instances compares and sends. The content of a definition is the
 * draft it can be written as, normalised, so that two definitions that work alike have the same content whatever the
 * order of their parts. It reads nothing from the database and stores nothing.
 */
@Service
public class ConnectorDefinitionExchange {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final TypeReference<Map<String, Object>> FIELDS = new TypeReference<>() {
  };
  private static final Pattern DOMAIN_WITH_HOST = Pattern.compile("(?i)https?://[^/?#]+.*");

  /** Headers whose fixed value is no secret. */
  private static final Set<String> HARMLESS_HEADERS = Set.of("accept", "accept-language", "content-type", "origin",
      "referer", "user-agent", "x-requested-with");
  private static final Pattern SECRET_PARAMETER = Pattern.compile("(?i).*(key|token|auth|secret|password|pwd|sig).*");

  private final ConnectorDraftValidator validator;

  public ConnectorDefinitionExchange(ConnectorDraftValidator validator) {
    this.validator = validator;
  }

  /**
   * The normalised content of a definition, without its name and description.
   *
   * @param draft       the content
   * @param fingerprint a hash of the content, equal exactly when the contents are
   */
  public record Content(ConnectorDraft draft, String fingerprint) {
  }

  /**
   * A field in which an offered definition differs from the own one.
   *
   * @param path         such as {@code endpoints[FS_HISTORY/SECURITY].urlTemplate}
   * @param ownValue     null when the own definition has no value
   * @param offeredValue null when the offered definition has no value
   */
  public record Difference(String path, String ownValue, String offeredValue) {
  }

  /** A fixed value that could be a secret written into the definition. */
  public record ConspicuousPlace(String path, String value) {
  }

  // ------------------------------------------------ Content ------------------------------------------------

  /**
   * The content of a stored or posted definition.
   *
   * @throws ConnectorDraftException when a draft cannot express the definition or it breaks a rule of a draft
   */
  public Content content(GenericConnectorDef def) {
    StoredConnectorDraft.requireExpressible(def);
    try {
      return content(StoredConnectorDraft.toDraft(def));
    } catch (IllegalArgumentException | NullPointerException _) {
      // A row written by hand can hold a value no enum knows or lack a mandatory one
      throw invalid("shortId", "gt.connector.draft.other.settings", def.getShortId());
    }
  }

  /** The content of a definition, empty when it has none. */
  public Optional<Content> findContent(GenericConnectorDef def) {
    try {
      return Optional.of(content(def));
    } catch (ConnectorDraftException _) {
      return Optional.empty();
    }
  }

  private Content content(ConnectorDraft draft) {
    ConnectorDraft checked = StoredConnectorDraft
        .toDraft(validator.toDefinition(with(draft, null, null, draft.httpHeaders(), draft.endpoints())));
    ConnectorDraft sorted = sorted(checked);
    return new Content(sorted, sha256(MAPPER.writeValueAsBytes(sorted)));
  }

  private static ConnectorDraft sorted(ConnectorDraft draft) {
    List<HttpHeader> headers = draft.httpHeaders().stream()
        .sorted(Comparator.comparing(ConnectorDefinitionExchange::headerKey)).toList();
    List<Endpoint> endpoints = draft.endpoints().stream().map(ConnectorDefinitionExchange::normalised)
        .sorted(Comparator.comparing(ConnectorDefinitionExchange::kind)).toList();
    String geoRestrictions = draft.geoRestrictions() == null ? null
        : String.join(" ", new TreeSet<>(Arrays.asList(draft.geoRestrictions().split("\\s+"))));
    return new ConnectorDraft(draft.shortId(), null, draft.domainUrl(), null, draft.needsApiKey(),
        draft.rateLimitType(), draft.rateLimitRequests(), draft.rateLimitPeriodSec(), draft.rateLimitConcurrent(),
        draft.intradayDelaySeconds(), draft.regexUrlPattern(), draft.needHistoryGapFiller(), draft.gbxDividerEnabled(),
        draft.supportedCategories(), geoRestrictions, headers, endpoints);
  }

  /** The texts the validator leaves as they are, because white space counts in them, lose only their empty form. */
  private static Endpoint normalised(Endpoint e) {
    return new Endpoint(e.feedSupport(), e.instrumentType(), e.urlTemplate(), e.responseFormat(), e.numberFormat(),
        e.dateFormatType(), emptyToNull(e.dateFormatPattern()), e.jsonDataStructure(), e.jsonDataPath(),
        e.jsonColumnNamesPath(), e.jsonStatusPath(), emptyToNull(e.jsonStatusOkValue()), emptyToNull(e.csvDelimiter()),
        e.csvSkipHeaderLines(), e.htmlCssSelector(), e.htmlExtractMode(), e.htmlTextCleanup(), e.htmlExtractRegex(),
        e.htmlSplitDelimiter(), e.tickerBuildStrategy(), emptyToNull(e.currencyPairSeparator()),
        emptyToNull(e.currencyPairSuffix()), e.tickerUppercase(), e.urlExtensionTemplate(), e.maxDataPoints(),
        e.options().stream().sorted(Comparator.comparing(Enum::name)).toList(),
        e.fieldMappings().stream().sorted(Comparator.comparing(FieldMapping::targetField)).toList());
  }

  private static ConnectorDraft with(ConnectorDraft draft, String readableName, Map<String, String> description,
      List<HttpHeader> headers, List<Endpoint> endpoints) {
    return new ConnectorDraft(draft.shortId(), readableName, draft.domainUrl(), description, draft.needsApiKey(),
        draft.rateLimitType(), draft.rateLimitRequests(), draft.rateLimitPeriodSec(), draft.rateLimitConcurrent(),
        draft.intradayDelaySeconds(), draft.regexUrlPattern(), draft.needHistoryGapFiller(), draft.gbxDividerEnabled(),
        draft.supportedCategories(), draft.geoRestrictions(), headers, endpoints);
  }

  /** The draft of a new connector: the offered content with the texts of the administrator who takes it over. */
  static ConnectorDraft named(Content content, String readableName, Map<String, String> description) {
    return with(content.draft(), readableName, description, content.draft().httpHeaders(), content.draft().endpoints());
  }

  static String kind(Endpoint endpoint) {
    return endpoint.feedSupport() + "/" + endpoint.instrumentType();
  }

  private static String headerKey(HttpHeader header) {
    return header.name().toLowerCase(Locale.ROOT);
  }

  private static String emptyToNull(String text) {
    return text == null || text.isEmpty() ? null : text;
  }

  private static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  // ------------------------------------------------ Supplier -----------------------------------------------

  /**
   * Checks whether the definition can be offered at all, apart from its state.
   *
   * @return its content with all endpoints
   * @throws ConnectorDraftException with the reason when it cannot
   */
  public Content requireOfferable(GenericConnectorDef def) {
    if (def.hasAutoToken()) {
      throw invalid("tokenConfigYaml", "gt.connector.gtnet.token.config");
    }
    if (!def.isActivated()) {
      throw invalid("activated", "gt.connector.gtnet.not.activated");
    }
    Content content = content(def);
    requireHost(content.draft());
    Content sent = sentPart(def, content)
        .orElseThrow(() -> invalid("endpoints", "gt.connector.gtnet.no.used.endpoint"));
    requireMappings(sent.draft());
    return content;
  }

  /**
   * What a peer receives of an offered definition: the endpoints that have delivered data.
   *
   * @return the part of the content that is sent, empty when the definition is not offered or may not be
   */
  public Optional<Connector> toOffer(GenericConnectorDef def) {
    if (def.getGtNetDefState() != GTNetDefinitionState.OFFERED) {
      return Optional.empty();
    }
    try {
      return sentPart(def, requireOfferable(def)).map(content -> toConnector(content));
    } catch (ConnectorDraftException _) {
      return Optional.empty();
    }
  }

  private Optional<Content> sentPart(GenericConnectorDef def, Content content) {
    Set<String> used = usedKinds(def);
    List<Endpoint> endpoints = content.draft().endpoints().stream().filter(endpoint -> used.contains(kind(endpoint)))
        .toList();
    return endpoints.isEmpty() ? Optional.empty()
        : Optional.of(content(with(content.draft(), null, null, content.draft().httpHeaders(), endpoints)));
  }

  /** The combinations of feed and instrument type that have delivered data, such as {@code FS_HISTORY/SECURITY}. */
  public static Set<String> usedKinds(GenericConnectorDef def) {
    return def.getEndpoints().stream().filter(GenericConnectorEndpoint::isEverUsedSuccessfully)
        .map(endpoint -> endpoint.getFeedSupport() + "/" + endpoint.getInstrumentType()).collect(Collectors.toSet());
  }

  public static Connector toConnector(Content content) {
    return MAPPER.convertValue(content.draft(), Connector.class);
  }

  /**
   * The state of a connector after it was saved by a user. Only an administrator decides what reaches a peer, so a
   * changed content ends the offer when somebody else saved it. A value that could be a secret ends it in any case.
   *
   * @param stored the definition before the change, still with its own endpoints and headers
   * @param saved  the definition as it is saved
   * @param user   the user who saves it
   */
  public GTNetDefinitionState stateAfterSave(GenericConnectorDef stored, GenericConnectorDef saved, User user) {
    GTNetDefinitionState state = stored.getGtNetDefState();
    if (state == GTNetDefinitionState.OWN) {
      return state;
    }
    Optional<Content> before = findContent(stored);
    Optional<Content> after = findContent(saved);
    if (before.isPresent() && after.isPresent() && before.get().fingerprint().equals(after.get().fingerprint())) {
      return state;
    }
    boolean admin = UserAccessHelper.isAdmin(user);
    if (state == GTNetDefinitionState.FROM_PEER) {
      return admin ? GTNetDefinitionState.OWN : state;
    }
    boolean staysOffered = admin && before.isPresent() && after.isPresent()
        && conspicuousPlaces(before.get()).containsAll(conspicuousPlaces(after.get()));
    return staysOffered ? state : GTNetDefinitionState.OWN;
  }

  /** The fixed values that could be a secret. It is a hint only, a secret elsewhere in a URL is not recognised. */
  public static List<ConspicuousPlace> conspicuousPlaces(Content content) {
    List<ConspicuousPlace> places = new ArrayList<>();
    for (HttpHeader header : content.draft().httpHeaders()) {
      if (!HARMLESS_HEADERS.contains(headerKey(header)) && !header.value().contains("{apiKey}")) {
        places.add(new ConspicuousPlace("httpHeaders[" + header.name() + "]", header.value()));
      }
    }
    for (Endpoint endpoint : content.draft().endpoints()) {
      String url = content.draft().domainUrl() + endpoint.urlTemplate();
      int query = url.indexOf('?');
      for (String parameter : query < 0 ? new String[0] : url.substring(query + 1).split("[&;#]")) {
        String[] nameAndValue = parameter.split("=", 2);
        if (nameAndValue.length == 2 && !nameAndValue[1].isEmpty() && !nameAndValue[1].contains("{")
            && SECRET_PARAMETER.matcher(nameAndValue[0]).matches()) {
          places.add(new ConspicuousPlace("endpoints[" + kind(endpoint) + "].urlTemplate?" + nameAndValue[0],
              nameAndValue[1]));
        }
      }
    }
    return places;
  }

  // ------------------------------------------------ Consumer -----------------------------------------------

  /**
   * Checks a definition of a peer by the rules of a draft and those of the exchange.
   *
   * @throws ConnectorDraftException for the first rule that is broken
   */
  public Content read(Connector offered) {
    if (offered == null) {
      throw invalid("definition", "gt.connector.draft.required");
    }
    Content content = content(ConnectorDraftReader.readDraft(MAPPER.convertValue(offered, FIELDS)));
    requireHost(content.draft());
    requireMappings(content.draft());
    return content;
  }

  private static void requireHost(ConnectorDraft draft) {
    if (!DOMAIN_WITH_HOST.matcher(draft.domainUrl()).matches()) {
      throw invalid("domainUrl", "gt.connector.gtnet.domain.host");
    }
  }

  private static void requireMappings(ConnectorDraft draft) {
    for (Endpoint endpoint : draft.endpoints()) {
      if (endpoint.fieldMappings().isEmpty()) {
        throw invalid("endpoints[" + kind(endpoint) + "].fieldMappings", "gt.connector.draft.required");
      }
    }
  }

  /**
   * Compares the common fields, the headers and the endpoints the offer contains. An additional own endpoint is no
   * difference.
   */
  public List<Difference> differences(Content own, Content offered) {
    List<Difference> differences = new ArrayList<>();
    compareFields("", MAPPER.valueToTree(own.draft()), MAPPER.valueToTree(offered.draft()),
        Set.of("httpHeaders", "endpoints"), differences);
    compareParts(own.draft().httpHeaders(), offered.draft().httpHeaders(), ConnectorDefinitionExchange::headerKey,
        (ownHeader, offeredHeader) -> {
          String ownValue = ownHeader == null ? null : ownHeader.value();
          String offeredValue = offeredHeader == null ? null : offeredHeader.value();
          if (!Objects.equals(ownValue, offeredValue)) {
            HttpHeader named = offeredHeader == null ? ownHeader : offeredHeader;
            differences.add(new Difference("httpHeaders[" + named.name() + "]", ownValue, offeredValue));
          }
        });
    Map<String, Endpoint> ownEndpoints = byKey(own.draft().endpoints(), ConnectorDefinitionExchange::kind);
    for (Endpoint endpoint : offered.draft().endpoints()) {
      String path = "endpoints[" + kind(endpoint) + "]";
      Endpoint ownEndpoint = ownEndpoints.get(kind(endpoint));
      if (ownEndpoint == null) {
        differences.add(new Difference(path, null, endpoint.urlTemplate()));
        continue;
      }
      compareFields(path + ".", MAPPER.valueToTree(ownEndpoint), MAPPER.valueToTree(endpoint), Set.of("fieldMappings"),
          differences);
      compareParts(ownEndpoint.fieldMappings(), endpoint.fieldMappings(), FieldMapping::targetField,
          (ownMapping, offeredMapping) -> {
            String target = (offeredMapping == null ? ownMapping : offeredMapping).targetField();
            compareFields(path + ".fieldMappings[" + target + "].", MAPPER.valueToTree(ownMapping),
                MAPPER.valueToTree(offeredMapping), Set.of("targetField"), differences);
          });
    }
    return differences;
  }

  private static void compareFields(String prefix, JsonNode own, JsonNode offered, Set<String> without,
      List<Difference> differences) {
    Set<String> names = new LinkedHashSet<>(own.propertyNames());
    names.addAll(offered.propertyNames());
    names.removeAll(without);
    for (String name : names) {
      String ownValue = text(own.get(name));
      String offeredValue = text(offered.get(name));
      if (!Objects.equals(ownValue, offeredValue)) {
        differences.add(new Difference(prefix + name, ownValue, offeredValue));
      }
    }
  }

  private static String text(JsonNode node) {
    if (node == null || node.isNull()) {
      return null;
    }
    if (node.isArray()) {
      return node.isEmpty() ? null : node.valueStream().map(JsonNode::asString).collect(Collectors.joining(", "));
    }
    return node.asString();
  }

  private static <T> void compareParts(List<T> own, List<T> offered, Function<T, String> key,
      BiConsumer<T, T> compare) {
    Map<String, T> ownByKey = byKey(own, key);
    Map<String, T> offeredByKey = byKey(offered, key);
    Set<String> keys = new TreeSet<>(ownByKey.keySet());
    keys.addAll(offeredByKey.keySet());
    keys.forEach(k -> compare.accept(ownByKey.get(k), offeredByKey.get(k)));
  }

  private static <T> Map<String, T> byKey(List<T> parts, Function<T, String> key) {
    return parts.stream().collect(Collectors.toMap(key, Function.identity()));
  }

  /** The own endpoints an offer does not contain. An update leaves them, but its common fields apply to them too. */
  public static List<String> endpointsNotOffered(Content own, Content offered) {
    Set<String> offeredKinds = offered.draft().endpoints().stream().map(ConnectorDefinitionExchange::kind)
        .collect(Collectors.toSet());
    return own.draft().endpoints().stream().map(ConnectorDefinitionExchange::kind)
        .filter(kind -> !offeredKinds.contains(kind)).toList();
  }

  /**
   * The own definition after an update: the common fields, headers and endpoints of the offer, the other own endpoints,
   * and the own name and description.
   *
   * @param stored  the stored definition
   * @param own     its content
   * @param offered the content of the offer
   * @return an unsaved definition that keeps every rule
   * @throws ConnectorDraftException when both do not fit together
   */
  GenericConnectorDef merge(GenericConnectorDef stored, Content own, Content offered) {
    Set<String> notOffered = new HashSet<>(endpointsNotOffered(own, offered));
    List<Endpoint> endpoints = new ArrayList<>(offered.draft().endpoints());
    own.draft().endpoints().stream().filter(endpoint -> notOffered.contains(kind(endpoint))).forEach(endpoints::add);
    ConnectorDraft names = StoredConnectorDraft.toDraft(stored);
    try {
      return validator.toSavableDefinition(with(offered.draft(), names.readableName(), names.description(),
          offered.draft().httpHeaders(), endpoints));
    } catch (ConnectorDraftException e) {
      throw new ConnectorDraftException(e.getReason(), pathByKind(e.getPath(), endpoints), e.getMessageKey(),
          e.getMessageArgs());
    }
  }

  /** The position within the merged list means nothing to the user, so the endpoint is named instead. */
  private static String pathByKind(String path, List<Endpoint> endpoints) {
    for (int i = 0; path != null && i < endpoints.size(); i++) {
      String indexed = "endpoints[" + i + "]";
      if (path.startsWith(indexed)) {
        return "endpoints[" + kind(endpoints.get(i)) + "]" + path.substring(indexed.length());
      }
    }
    return path;
  }
}
