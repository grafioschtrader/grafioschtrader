package grafioschtrader.connector.instrument.generic;

import static grafioschtrader.connector.instrument.generic.ConnectorDraftException.invalid;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import grafiosch.entities.User;
import grafiosch.exceptions.DataViolation;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.GlobalConstants;
import grafioschtrader.common.GuardedText;
import grafioschtrader.connector.instrument.FeedConnectorHelper;
import grafioschtrader.connector.instrument.generic.ConnectorCheckCases.Case;
import grafioschtrader.connector.instrument.generic.ConnectorCheckCases.Reference;
import grafioschtrader.connector.instrument.generic.ConnectorCheckCases.Split;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.InstrumentType;
import grafioschtrader.connector.instrument.generic.ConnectorDraftException.Reason;
import grafioschtrader.connector.instrument.generic.ConnectorTestCase.CurrencyCase;
import grafioschtrader.connector.instrument.generic.ConnectorTestCase.SecurityCase;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Example;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.types.TickerBuildStrategy;

/**
 * Tries the draft of a generic connector with real requests and says whether GT could use it. Nothing is stored.
 *
 * <p>
 * Everything that can be refused without a request is refused first; only then the check takes its place, because a
 * user may run one at a time, and its unit of the daily budget. All database access happens before the first request,
 * so that a slow provider holds no connection of the pool.
 * </p>
 */
@Service
public class ConnectorDraftCheckService {

  static final Duration TIME_LIMIT = Duration.ofSeconds(40);
  private static final Duration REGEX_TIME_LIMIT = Duration.ofSeconds(1);

  private final ConnectorDraftValidator validator;
  private final GenericConnectorApiKeys apiKeys;
  private final GenericConnectorDefJpaRepository connectorDefs;
  private final SecurityJpaRepository securities;
  private final CurrencypairJpaRepository currencypairs;
  private final HistoryquoteJpaRepository historyquotes;
  private final SecuritysplitJpaRepository securitysplits;
  private final ConnectorCheckBudget budget;
  private final Clock clock;
  private final ConnectorDraftChecker checker;
  private final Set<Integer> usersWithRunningCheck = ConcurrentHashMap.newKeySet();

  @Autowired
  public ConnectorDraftCheckService(ConnectorDraftValidator validator, GenericConnectorApiKeys apiKeys,
      GenericConnectorDefJpaRepository connectorDefs, SecurityJpaRepository securities,
      CurrencypairJpaRepository currencypairs, HistoryquoteJpaRepository historyquotes,
      SecuritysplitJpaRepository securitysplits, ConnectorCheckBudget budget) {
    this(validator, apiKeys, connectorDefs, securities, currencypairs, historyquotes, securitysplits, budget,
        GenericConnectorHttp.publicAddressesOnly(), Clock.systemDefaultZone(), TIME_LIMIT);
  }

  /** With other addresses, another day or another time limit, for tests. */
  ConnectorDraftCheckService(ConnectorDraftValidator validator, GenericConnectorApiKeys apiKeys,
      GenericConnectorDefJpaRepository connectorDefs, SecurityJpaRepository securities,
      CurrencypairJpaRepository currencypairs, HistoryquoteJpaRepository historyquotes,
      SecuritysplitJpaRepository securitysplits, ConnectorCheckBudget budget, GenericConnectorHttp http, Clock clock,
      Duration timeLimit) {
    this.validator = validator;
    this.apiKeys = apiKeys;
    this.connectorDefs = connectorDefs;
    this.securities = securities;
    this.currencypairs = currencypairs;
    this.historyquotes = historyquotes;
    this.securitysplits = securitysplits;
    this.budget = budget;
    this.clock = clock;
    this.checker = new ConnectorDraftChecker(http, clock, timeLimit);
  }

  /**
   * Checks a draft. It may carry the short id of a connector the user can still change, so that a change is tried
   * before it is saved.
   *
   * @param draft    the draft
   * @param testCase the instruments to try
   * @param user     the user who asks; their tenant decides which private securities can be compared with
   * @return the outcome, also when the provider cannot be used
   * @throws ConnectorDraftException                              when the draft or the test case breaks a rule or
   *                                                              another check is running
   * @throws grafiosch.exceptions.LimitEntityTransactionException when the budget of the day is used up
   */
  public ConnectorCheckResult check(ConnectorDraft draft, ConnectorTestCase testCase, User user) {
    GenericConnectorDef def = validator.toDefinition(draft);
    Optional<GenericConnectorDef> own = connectorDefs.findByShortId(def.getShortId())
        .filter(stored -> StoredConnectorDraft.isChangeable(stored, user));
    if (own.isPresent()) {
      StoredConnectorDraft.requireSameDomain(own.get(), def);
    } else {
      checkShortId(def.getShortId());
    }
    return check(def, cases(def, testCase, user.getIdTenant(), null), user);
  }

  /**
   * Checks a connector a GTNet peer offers, before it is taken over. An endpoint whose feed the example does not name
   * stays unchecked. When the instrument of the example exists here, the closing prices are compared with it.
   *
   * @param offered            the offered definition
   * @param examples           the examples of one peer, at most one per instrument type
   * @param idGenericConnector the own connector the offer would update, null for a new one
   * @param user               the user who asks
   * @return the outcome, also when the provider cannot be used
   * @throws ConnectorDraftException                              when the offer or an example breaks a rule or another
   *                                                              check is running
   * @throws grafiosch.exceptions.LimitEntityTransactionException when the budget of the day is used up
   */
  public ConnectorCheckResult checkOffer(ConnectorDraft offered, List<Example> examples, Integer idGenericConnector,
      User user) {
    GenericConnectorDef def = validator.toDefinition(offered);
    if (idGenericConnector == null) {
      checkShortId(def.getShortId());
    } else {
      StoredConnectorDraft.requireSameDomain(
          connectorDefs.findById(idGenericConnector).filter(own -> own.getShortId().equals(def.getShortId()))
              .orElseThrow(() -> invalid("shortId", "gt.connector.draft.not.found", def.getShortId())),
          def);
    }
    Set<String> kinds = examples.stream()
        .flatMap(example -> example.feeds().stream().map(feed -> feed + "/" + example.instrumentType()))
        .collect(Collectors.toSet());
    ConnectorTestCase testCase = new ConnectorTestCase(
        example(examples, InstrumentType.SECURITY)
            .map(e -> new SecurityCase(e.historyExtension(), e.intraExtension(), findPublicSecurity(e))).orElse(null),
        example(examples, InstrumentType.CURRENCY).map(e -> new CurrencyCase(e.historyExtension(), e.intraExtension(),
            e.fromCurrency(), e.toCurrency(), findCurrencypair(e))).orElse(null),
        null);
    return check(def, cases(def, testCase, user.getIdTenant(), kinds), user);
  }

  private static Optional<Example> example(List<Example> examples, InstrumentType type) {
    return examples.stream().filter(example -> type.name().equals(example.instrumentType())).findFirst();
  }

  private Integer findPublicSecurity(Example example) {
    if (example.isin() == null || example.currency() == null) {
      return null;
    }
    Security security = securities.findByIsinAndCurrency(example.isin(), example.currency());
    return security == null || security.getIdTenantPrivate() != null ? null : security.getIdSecuritycurrency();
  }

  private Integer findCurrencypair(Example example) {
    Currencypair pair = currencypairs.findByFromCurrencyAndToCurrency(example.fromCurrency(), example.toCurrency());
    return pair == null ? null : pair.getIdSecuritycurrency();
  }

  private ConnectorCheckResult check(GenericConnectorDef def, ConnectorCheckCases cases, User user) {
    if (!ConnectorDraftChecker.sendsRequests(def, cases)) {
      return checker.check(def, cases, () -> {
      });
    }
    Integer idUser = user.getIdUser();
    if (!usersWithRunningCheck.add(idUser)) {
      throw new ConnectorDraftException(Reason.BUSY, null, "gt.connector.draft.busy");
    }
    try {
      budget.reserve(user);
    } catch (RuntimeException e) {
      usersWithRunningCheck.remove(idUser);
      throw e;
    }
    return checker.check(def, cases, () -> usersWithRunningCheck.remove(idUser));
  }

  /**
   * Refuses a short id that another generic connector uses or that belongs to another data provider.
   *
   * @param shortId the short id of a draft
   * @throws ConnectorDraftException when it cannot be used
   */
  void checkShortId(String shortId) {
    if (connectorDefs.findByShortId(shortId).isPresent()) {
      throw invalid("shortId", "gt.connector.draft.short.id.exists", shortId);
    }
    try {
      apiKeys.checkNewShortId(shortId);
    } catch (DataViolationException e) {
      DataViolation violation = e.getDataViolation().getFirst();
      throw invalid("shortId", violation.getMessageKey(), violation.getData());
    }
  }

  // ------------------------------------------------ Test case ----------------------------------------------

  private ConnectorCheckCases cases(GenericConnectorDef def, ConnectorTestCase testCase, Integer idTenant,
      Set<String> kinds) {
    LocalDate fromDate = fromDate(testCase.fromDate());
    LocalDate from = fromDate == null ? LocalDate.parse(GlobalConstants.OLDEST_TRADING_DAY) : fromDate;
    ConnectorCheckCases cases = new ConnectorCheckCases(
        testCase.security() == null ? null : securityCase(testCase.security(), idTenant, from),
        testCase.currency() == null ? null : currencyCase(testCase.currency(), from), fromDate, kinds);
    for (GenericConnectorEndpoint endpoint : def.getEndpoints()) {
      if (cases.covers(endpoint) && endpoint.getTickerBuildStrategy() == TickerBuildStrategy.URL_EXTEND
          && endpoint.getUrlTemplate().contains("{ticker}")) {
        checkExtension(def, endpoint, ConnectorCheckCases.extension(cases.of(endpoint), endpoint));
      }
    }
    return cases;
  }

  private LocalDate fromDate(String text) {
    if (text == null || text.isBlank()) {
      return null;
    }
    try {
      LocalDate date = LocalDate.parse(text);
      if (!date.isBefore(LocalDate.parse(GlobalConstants.OLDEST_TRADING_DAY)) && date.isBefore(LocalDate.now(clock))) {
        return date;
      }
    } catch (DateTimeParseException _) {
      // Same answer as for a date outside the range
    }
    throw invalid("testCase.fromDate", "gt.connector.draft.from.date", GlobalConstants.OLDEST_TRADING_DAY);
  }

  /** The user interface refuses an extension that does not match the pattern, so the check does too. */
  private static void checkExtension(GenericConnectorDef def, GenericConnectorEndpoint endpoint, String extension) {
    String path = "testCase." + ("SECURITY".equals(endpoint.getInstrumentType()) ? "security." : "currency.")
        + ("FS_HISTORY".equals(endpoint.getFeedSupport()) ? "historyExtension" : "intraExtension");
    if (def.getRegexUrlPattern() != null) {
      boolean matches;
      try {
        matches = GuardedText.matches(Pattern.compile(def.getRegexUrlPattern()), extension, REGEX_TIME_LIMIT);
      } catch (IllegalStateException | StackOverflowError _) {
        throw invalid("regexUrlPattern", "gt.connector.draft.regex.slow");
      }
      if (!matches) {
        throw invalid(path, "gt.connector.draft.extension.pattern");
      }
    }
    try {
      URI.create("https://host/" + extension);
    } catch (IllegalArgumentException _) {
      throw invalid(path, "gt.connector.draft.extension.invalid");
    }
  }

  private Case securityCase(SecurityCase testCase, Integer idTenant, LocalDate from) {
    Security security = null;
    Reference reference = null;
    if (testCase.idSecuritycurrency() != null) {
      security = securities
          .findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency(testCase.idSecuritycurrency(), idTenant);
      if (security == null) {
        throw notVisible("testCase.security.idSecuritycurrency");
      }
      List<Split> splits = securitysplits.findByIdSecuritycurrencyOrderBySplitDateAsc(testCase.idSecuritycurrency())
          .stream().map(split -> new Split(split.getSplitDate(), split.getFactor())).toList();
      reference = new Reference(closes(testCase.idSecuritycurrency(), from), splits,
          FeedConnectorHelper.getMinorUnitDivider(security));
    }
    String history = blankToNull(testCase.historyExtension());
    return new Case(history, intraExtension(testCase.intraExtension(), history), security, null, reference);
  }

  private Case currencyCase(CurrencyCase testCase, LocalDate from) {
    String fromCurrency = currency(testCase.fromCurrency(), "fromCurrency");
    String toCurrency = currency(testCase.toCurrency(), "toCurrency");
    if ((fromCurrency == null) != (toCurrency == null)) {
      throw invalid("testCase.currency." + (fromCurrency == null ? "fromCurrency" : "toCurrency"),
          "gt.connector.draft.required");
    }
    Currencypair pair = null;
    Reference reference = null;
    if (testCase.idSecuritycurrency() != null) {
      pair = currencypairs.findById(testCase.idSecuritycurrency())
          .orElseThrow(() -> notVisible("testCase.currency.idSecuritycurrency"));
      if (fromCurrency != null
          && !(fromCurrency.equals(pair.getFromCurrency()) && toCurrency.equals(pair.getToCurrency()))) {
        throw invalid("testCase.currency.idSecuritycurrency", "gt.connector.draft.other.pair",
            pair.getFromCurrency() + "/" + pair.getToCurrency());
      }
      reference = new Reference(closes(testCase.idSecuritycurrency(), from), List.of(), 1);
    } else if (fromCurrency != null) {
      pair = new Currencypair(fromCurrency, toCurrency);
    }
    String history = blankToNull(testCase.historyExtension());
    return new Case(history, intraExtension(testCase.intraExtension(), history), null, pair, reference);
  }

  /** Cryptocurrencies have no ISO code, so only the form is checked. */
  private static String currency(String code, String field) {
    if (code == null || code.isBlank()) {
      return null;
    }
    if (!code.matches("[A-Z0-9]{2,5}")) {
      throw invalid("testCase.currency." + field, "gt.connector.draft.currency");
    }
    return code;
  }

  private Map<LocalDate, Double> closes(Integer idSecuritycurrency, LocalDate from) {
    return historyquotes
        .findByIdSecuritycurrencyAndDateBetweenOrderByDate(idSecuritycurrency, from, LocalDate.now(clock)).stream()
        .filter(Securitysplit::isTraded)
        .collect(Collectors.toMap(Historyquote::getDate, Historyquote::getClose, (first, _) -> first));
  }

  private static ConnectorDraftException notVisible(String path) {
    return new ConnectorDraftException(Reason.NOT_VISIBLE, path, "gt.connector.draft.not.visible");
  }

  private static String intraExtension(String intra, String history) {
    return intra == null || intra.isBlank() ? history : intra;
  }

  private static String blankToNull(String text) {
    return text == null || text.isBlank() ? null : text;
  }
}
