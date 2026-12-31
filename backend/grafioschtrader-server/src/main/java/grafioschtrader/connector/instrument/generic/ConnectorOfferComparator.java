package grafioschtrader.connector.instrument.generic;

import static grafioschtrader.connector.instrument.generic.ConnectorDraftException.invalid;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import grafioschtrader.common.GuardedText;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.generic.ConnectorDefinitionExchange.Content;
import grafioschtrader.connector.instrument.generic.ConnectorDefinitionExchange.Difference;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.service.GlobalparametersService;
import io.swagger.v3.oas.annotations.media.Schema;

/** Compares the connector definition of a peer with the connector of the same short id on this installation. */
@Service
public class ConnectorOfferComparator {

  /** For all URL extensions of one connector together. */
  private static final Duration PATTERN_TIME_LIMIT = Duration.ofSeconds(1);

  private final ConnectorDefinitionExchange exchange;
  private final GenericConnectorApiKeys apiKeys;
  private final GenericConnectorDefJpaRepository connectorDefs;
  private final SecurityJpaRepository securities;
  private final CurrencypairJpaRepository currencypairs;
  private final GlobalparametersService globalparametersService;

  public ConnectorOfferComparator(ConnectorDefinitionExchange exchange, GenericConnectorApiKeys apiKeys,
      GenericConnectorDefJpaRepository connectorDefs, SecurityJpaRepository securities,
      CurrencypairJpaRepository currencypairs, GlobalparametersService globalparametersService) {
    this.exchange = exchange;
    this.apiKeys = apiKeys;
    this.connectorDefs = connectorDefs;
    this.securities = securities;
    this.currencypairs = currencypairs;
    this.globalparametersService = globalparametersService;
  }

  /** What can be done with an offer. */
  public enum OfferState {
    /** The short id is free, the connector can be taken over. */
    NEW,
    /** The own connector does the same. */
    IDENTICAL,
    /** The own connector can be updated. */
    DIFFERENT,
    /** The own connector differs, but does not fit together with the offer. */
    CONFLICT,
    /** The short id belongs to something else. */
    SHORT_ID_TAKEN,
    /** The own connector uses a setting the exchange does not know. */
    NOT_COMPARABLE,
    /** The offer breaks a rule. */
    UNUSABLE
  }

  /**
   * The outcome of a comparison.
   *
   * @param state          what can be done
   * @param problem        why nothing can be done, null when something can or need not be done
   * @param own            the connector with the same short id, null for none
   * @param ownFingerprint of its content, null when it has none or belongs to another provider
   * @param differences    empty except for {@code DIFFERENT} and {@code CONFLICT}
   * @param impact         null except for {@code DIFFERENT}
   */
  public record Comparison(OfferState state, ConnectorDraftException problem, GenericConnectorDef own,
      String ownFingerprint, List<Difference> differences, Impact impact) {

    private static Comparison refused(OfferState state, GenericConnectorDef own, ConnectorDraftException problem) {
      return new Comparison(state, problem, own, null, List.of(), null);
    }
  }

  @Schema(description = "What an update of the connector affects on this installation")
  public record Impact(@Schema(description = "Instruments using the connector") long instruments,
      @Schema(description = "Of those, active ones whose history is no longer loaded after failures") long exhaustedHistory,
      @Schema(description = "Of those, active ones whose last price is no longer loaded after failures") long exhaustedIntra,
      @Schema(description = """
          Own endpoints the peer does not offer, such as FS_INTRA/SECURITY. Changed common fields and headers apply to
          them too""") List<String> endpointsNotOffered, @Schema(description = """
          Instruments whose URL extension does not match the offered pattern. Null when the pattern does not change or
          evaluating it takes too long""") Integer extensionsNotMatching,
      @Schema(description = "The offered pattern takes too long to be evaluated") boolean patternTooSlow,
      @Schema(description = "The connector needs an API key after the update but not before it") boolean needsNewApiKey,
      @Schema(description = "An API key is already stored under the short id") boolean apiKeyStored) {
  }

  /**
   * Compares an offer that keeps all rules with the own connector.
   *
   * @param offered the content of the offer
   */
  public Comparison compare(Content offered) {
    String shortId = offered.draft().shortId();
    Optional<GenericConnectorDef> stored = connectorDefs.findByShortId(shortId);
    if (stored.isEmpty()) {
      return compareWithFreeShortId(shortId);
    }
    GenericConnectorDef own = stored.get();
    if (!own.getDomainUrl().equals(offered.draft().domainUrl())) {
      return Comparison.refused(OfferState.SHORT_ID_TAKEN, own,
          invalid("domainUrl", "gt.connector.gtnet.other.domain", shortId, own.getDomainUrl()));
    }
    Optional<Content> content = exchange.findContent(own);
    if (content.isEmpty()) {
      return Comparison.refused(OfferState.NOT_COMPARABLE, own,
          invalid("shortId", "gt.connector.gtnet.not.comparable", shortId));
    }
    return compare(own, content.get(), offered);
  }

  private Comparison compareWithFreeShortId(String shortId) {
    if (apiKeys.isReserved(shortId)) {
      return Comparison.refused(OfferState.SHORT_ID_TAKEN, null,
          invalid("shortId", "gt.connector.def.short.id.reserved", shortId));
    }
    // A key without a connector would be sent to the address of the offer as soon as the connector is activated
    if (apiKeys.hasStoredKey(shortId)) {
      return Comparison.refused(OfferState.SHORT_ID_TAKEN, null,
          invalid("shortId", "gt.connector.gtnet.key.left", shortId));
    }
    return new Comparison(OfferState.NEW, null, null, null, List.of(), null);
  }

  private Comparison compare(GenericConnectorDef own, Content content, Content offered) {
    List<Difference> differences = exchange.differences(content, offered);
    if (differences.isEmpty()) {
      return new Comparison(OfferState.IDENTICAL, null, own, content.fingerprint(), differences, null);
    }
    try {
      exchange.merge(own, content, offered);
    } catch (ConnectorDraftException e) {
      return new Comparison(OfferState.CONFLICT, e, own, content.fingerprint(), differences, null);
    }
    return new Comparison(OfferState.DIFFERENT, null, own, content.fingerprint(), differences,
        impact(content, offered));
  }

  private Impact impact(Content own, Content offered) {
    String shortId = own.draft().shortId();
    String idConnector = BaseFeedConnector.ID_PREFIX + shortId;
    LocalDate today = LocalDate.now();
    Integer notMatching = null;
    boolean tooSlow = false;
    String pattern = offered.draft().regexUrlPattern();
    if (pattern != null && !Objects.equals(pattern, own.draft().regexUrlPattern())) {
      try {
        notMatching = countNotMatching(Pattern.compile(pattern), idConnector);
      } catch (GuardedText.TooSlowException | StackOverflowError _) {
        tooSlow = true;
      }
    }
    return new Impact(securities.countByAnyConnectorId(idConnector) + currencypairs.countByAnyConnectorId(idConnector),
        connectorDefs.countExhaustedHistory(idConnector, globalparametersService.getMaxHistoryRetry(), today),
        connectorDefs.countExhaustedIntra(idConnector, globalparametersService.getMaxIntraRetry(), today),
        ConnectorDefinitionExchange.endpointsNotOffered(own, offered), notMatching, tooSlow,
        offered.draft().needsApiKey() && !own.draft().needsApiKey(), apiKeys.hasStoredKey(shortId));
  }

  private int countNotMatching(Pattern pattern, String idConnector) {
    long deadline = System.nanoTime() + PATTERN_TIME_LIMIT.toNanos();
    return (int) connectorDefs.findUrlExtensions(idConnector).stream()
        .filter(extensions -> doesNotMatch(pattern, extensions.getHistoryExtension(), deadline)
            || doesNotMatch(pattern, extensions.getIntraExtension(), deadline))
        .count();
  }

  private static boolean doesNotMatch(Pattern pattern, String extension, long deadline) {
    if (extension == null) {
      return false;
    }
    if (System.nanoTime() - deadline > 0) {
      throw new GuardedText.TooSlowException();
    }
    return !pattern.matcher(GuardedText.until(extension, deadline, System::nanoTime)).matches();
  }
}
