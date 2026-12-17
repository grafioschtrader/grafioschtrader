package grafioschtrader.ppimport;

import static grafioschtrader.config.LimitKeyConfig.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.BaseConstants;
import grafiosch.dto.LimitKey;
import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.entities.User;
import grafiosch.service.EntityLimitService;
import grafiosch.types.Language;
import grafioschtrader.dto.PpAnalysisResult;
import grafioschtrader.dto.PpAnalysisResult.*;
import grafioschtrader.dto.PpImportMapping;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.ppimport.PpClientData.Instrument;
import grafioschtrader.ppimport.PpClientData.PpBooking;
import grafioschtrader.repository.*;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CostBasisMethod;
import grafioschtrader.types.PpBondDenomination;
import grafioschtrader.types.PpFindingCode;
import grafioschtrader.types.PpSplitBasis;
import grafioschtrader.types.SpecialInvestmentInstruments;

/** Compares a single uploaded snapshot to the acting tenant and shared market data without creating missing data. */
@Service
public class PpAnalysisService {
  /** Higher PP file versions may contain fields and transaction types absent from the reference exports. */
  private static final int LATEST_TESTED_VERSION = 70;

  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private PortfolioJpaRepository portfolios;
  @Autowired
  private TradingDaysPlusJpaRepository days;
  @Autowired
  private TradingPlatformPlanJpaRepository plans;
  @Autowired
  private CurrencypairJpaRepository pairs;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private SecuritysplitJpaRepository splits;
  @Autowired
  private HistoryquoteJpaRepository quotes;
  @Autowired
  private EntityLimitService limits;
  @Autowired
  private GlobalparametersService parameters;
  @Autowired
  private MessageSource messages;
  @Autowired
  private PpWatchlistsAndPrices extras;

  /**
   * Rebuild dependent choices and findings for the current tenant.
   *
   * @param user       authenticated caller
   * @param format     source container format
   * @param data       normalized snapshot
   * @param selections explicit GT security ids by PP UUID
   * @param preview    whether to include optional watchlists and prices
   * @param mapping    current editor layout or null
   * @param today      calendar day in the caller's time zone
   * @return proposed layout, matches, findings and localized choices
   * @throws grafiosch.exceptions.DataViolationException if a submitted selection is invalid
   */
  @Transactional(readOnly = true)
  public PpAnalysisResult analyze(User user, String format, PpClientData data, Map<String, Integer> selections,
      boolean preview, PpImportMapping mapping, LocalDate today) {
    var tenant = tenants.findById(user.getIdTenant()).orElseThrow();
    Locale locale = user.createAndGetJavaLocale();
    List<Finding> findings = new ArrayList<>();
    var report = new PpDiagnostics(messages, locale, findings);
    var calendar = days.findAll().stream().map(TradingDaysPlus::getTradingDate).collect(Collectors.toSet());
    var precision = parameters.getCurrencyPrecision();
    var ledger = new PpLedger(data, tenant.getCurrency(), tenant.getClosedUntil(), calendar,
        code -> precision.getOrDefault(code, BaseConstants.FID_STANDARD_FRACTION_DIGITS), report);
    var existing = portfolios.findByIdTenantOrderByName(user.getIdTenant()).stream().map(p -> p.getName()).toList();
    var proposals = new PpStructure(data, existing, ledger, report).proposals(data.baseCurrency());
    var relevant = new HashSet<>(ledger.byInstrument.keySet());
    data.watches().forEach(w -> relevant.addAll(w.members()));
    Map<String, Security> mapped = new HashMap<>();
    var matches = data.instruments().stream().filter(s -> relevant.contains(s.id())).map(s -> match(user.getIdTenant(),
        s, ledger.byInstrument.getOrDefault(s.id(), List.of()), selections.get(s.id()), report, mapped)).toList();
    if (!mapped.keySet().containsAll(selections.keySet())) {
      throw PpFileReader.invalid("mapping");
    }
    var missing = ledger.pairs.stream().filter(pair -> {
      String[] codes = pair.split("/", 2);
      return pairs.findByFromCurrencyAndToCurrency(codes[0], codes[1]) == null;
    }).toList();
    missing.forEach(pair -> report.report(false, pair, PpFindingCode.PAIR));
    var ignored = data.ignored().entrySet().stream().filter(e -> e.getValue() > 0)
        .map(e -> new Count(label(e.getKey(), locale), e.getValue())).toList();
    warnings(data, report, ignored);
    List<Shortfall> shortfalls = new ArrayList<>();
    check(user, KEY_PORTFOLIO, proposals.size(), shortfalls);
    check(user, KEY_CASH_ACCOUNT, data.accounts().size(), shortfalls);
    check(user, KEY_SECURITY_ACCOUNT, data.depots().size(), shortfalls);
    check(user, KEY_TRANSACTION, ledger.rows, shortfalls);
    if (preview && !data.bookings().isEmpty()) {
      extras.plan(user, data, mapped, shortfalls, report, today);
    }
    shortfalls.forEach(report::limit);
    return new PpAnalysisResult(format, data.version(), data.baseCurrency(), ledger.counts(), proposals, matches,
        missing, ignored, shortfalls, findings,
        options(locale, preview ? PpMappingOptions.derive(proposals, mapping) : null));
  }

  private Options options(Locale locale, LayoutOptions layout) {
    var language = Language.getByCode(locale.getLanguage());
    var available = plans.findAll().stream().map(p -> {
      String name = language == null ? null : p.getPlatformPlanNameByLanguage(language);
      if (name == null || name.isBlank()) {
        name = Arrays.stream(Language.values()).map(p::getPlatformPlanNameByLanguage)
            .filter(n -> n != null && !n.isBlank()).findFirst().orElseGet(() -> label("unnamed.plan", locale));
      }
      return new ValueKeyHtmlSelectOptions(p.getId().toString(), name);
    }).sorted().toList();
    return new Options(available, options(CostBasisMethod.values(), locale), options(PpSplitBasis.values(), locale),
        options(PpBondDenomination.values(), locale), layout);
  }

  private List<ValueKeyHtmlSelectOptions> options(Enum<?>[] choices, Locale locale) {
    return Arrays.stream(choices).map(choice -> {
      // The existing field label "units" already maps to UNITS in the client bundle.
      String key = choice == PpBondDenomination.UNITS ? "units" : choice.name();
      return new ValueKeyHtmlSelectOptions(choice.name(), messages.getMessage(key, null, locale));
    }).toList();
  }

  private void warnings(PpClientData data, PpLedger.Diagnostic report, List<Count> ignored) {
    if (data.version() > LATEST_TESTED_VERSION) {
      report.report(false, report.number(data.version()), PpFindingCode.VERSION);
    }
    if (data.bookings().isEmpty()
        && !(data.accounts().isEmpty() && data.depots().isEmpty() && data.instruments().isEmpty())) {
      report.report(false, "", PpFindingCode.EMPTY);
    }
    if (!data.depots().isEmpty() && plans.count() == 0) {
      report.report(true, "", PpFindingCode.PLATFORM);
    }
    data.conversions().forEach((code, n) -> report.report(false, code + " × " + report.number(n), PpFindingCode.MINOR));
    ignored.forEach(c -> report.report(false, c.label() + " × " + report.number(c.count()), PpFindingCode.IGNORED));
  }

  private String label(String key, Locale locale) {
    return messages.getMessage("gt.ppimport." + key, null, locale);
  }

  private void check(User user, LimitKey key, int required, List<Shortfall> shortfalls) {
    if (required > 0 && !limits.fitsWithinLimit(user, key, null, required)) {
      int available = limits.resolve(user, key).orElseThrow() - limits.count(user, key, null);
      shortfalls.add(new Shortfall(key.entityName(), required, Math.max(available, 0)));
    }
  }

  private InstrumentMatch match(Integer tenant, Instrument s, List<PpBooking> bookings, Integer selected,
      PpLedger.Diagnostic report, Map<String, Security> resolved) {
    boolean watchOnly = bookings.isEmpty();
    var candidates = candidates(tenant, s, selected, watchOnly, report);
    Integer id = candidates.stream().filter(Candidate::proposed).map(Candidate::idSecuritycurrency).findFirst()
        .orElse(null);
    if (id == null && !watchOnly) {
      report.report(true, s.name(), PpFindingCode.UNRESOLVED);
    }
    Security mapped = id == null ? null : resolve(tenant, s.currency(), id, watchOnly);
    if (mapped != null) {
      resolved.put(s.id(), mapped);
    }
    boolean bond = !watchOnly && mapped != null && isBond(mapped);
    var ratios = new ArrayList<Ratio>();
    var closes = new TreeMap<LocalDate, Double>();
    if (mapped != null && !watchOnly) {
      LocalDate first = bookings.getFirst().date();
      LocalDate last = bookings.getLast().date();
      quotes.findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc(id, first)
          .ifPresent(q -> closes.put(q.getDate(), q.getClose()));
      if (last.isAfter(first)) {
        quotes.findByIdSecuritycurrencyAndDateBetweenOrderByDate(id, first.plusDays(1), last)
            .forEach(q -> closes.put(q.getDate(), q.getClose()));
      }
      inspect(mapped, bookings, report, ratios, closes);
    }
    return new InstrumentMatch(s.id(), s.name(), s.currency(), s.isin(), s.ticker(), s.wkn(), s.target(), candidates,
        detect(id, s, bookings, report, closes), bond, ratios, watchOnly);
  }

  private List<Candidate> candidates(Integer tenant, Instrument s, Integer selected, boolean watchOnly,
      PpLedger.Diagnostic report) {
    var candidates = new ArrayList<Candidate>();
    if (selected != null) {
      candidates.add(candidate(resolve(tenant, s.currency(), selected, watchOnly), true));
    } else if (s.target().isBlank() && !s.isin().isBlank()) {
      Security exact = securities.findByIsinAndCurrency(s.isin(), s.currency());
      if (exact != null) {
        if (!visible(exact, tenant)) {
          report.report(!watchOnly, s.name(), PpFindingCode.PRIVATE);
        } else {
          boolean eligible = watchOnly || !exact.isMarginInstrument() && exact.getAssetClass()
              .getSpecialInvestmentInstrument() != SpecialInvestmentInstruments.NON_INVESTABLE_INDICES;
          candidates.add(candidate(exact, eligible));
          if (!eligible) {
            report.report(true, s.name(), PpFindingCode.INELIGIBLE);
          }
        }
      }
      securities.findByIsin(s.isin()).stream().filter(g -> !g.getCurrency().equalsIgnoreCase(s.currency()))
          .filter(g -> visible(g, tenant)).forEach(g -> candidates.add(candidate(g, false)));
    } else if (s.target().isBlank() && !s.ticker().isBlank()) {
      Security hint = securities.findByTickerSymbolAndCurrency(s.ticker(), s.currency());
      if (hint != null && visible(hint, tenant)) {
        candidates.add(candidate(hint, false));
      }
    }
    return candidates;
  }

  /**
   * Look up and validate a tenant-visible security.
   *
   * @param tenant    tenant id
   * @param currency  required quote currency
   * @param id        selected GT security id
   * @param watchOnly whether the security has no bookings
   * @return eligible security
   * @throws grafiosch.exceptions.DataViolationException if the selection is inaccessible or invalid
   */
  Security resolve(Integer tenant, String currency, Integer id, boolean watchOnly) {
    Security security = securities.findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency(id, tenant);
    return requireEligible(security, currency, watchOnly);
  }

  /**
   * Check whether a visible security can be used for this source instrument.
   *
   * @param security  lookup result or null
   * @param currency  expected quote currency
   * @param watchOnly whether to permit non-tradable instruments
   * @return the validated security
   * @throws grafiosch.exceptions.DataViolationException if absent, in another currency or unsuitable for trading
   */
  static Security requireEligible(Security security, String currency, boolean watchOnly) {
    if (security == null || !currency.equals(security.getCurrency())
        || !watchOnly && (security.isMarginInstrument() || security.getAssetClass()
            .getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.NON_INVESTABLE_INDICES)) {
      throw PpFileReader.invalid("mapping");
    }
    return security;
  }

  /**
   * Determine whether the user must choose a denomination.
   *
   * @param security mapped security
   * @return true for fixed income and convertible bonds
   */
  static boolean isBond(Security security) {
    var type = security.getAssetClass().getCategoryType();
    return type == AssetclassType.FIXED_INCOME || type == AssetclassType.CONVERTIBLE_BOND;
  }

  /**
   * Check activity dates for all bookings and calculate price ratios only for operations with a trade price.
   *
   * @param security mapped GT listing
   * @param bookings operations referencing the listing
   * @param report   sink for activity and price coverage warnings
   * @param ratios   destination for ratios in source order
   * @param history  adjusted GT closes by date
   */
  static void inspect(Security security, List<PpBooking> bookings, PpLedger.Diagnostic report, List<Ratio> ratios,
      TreeMap<LocalDate, Double> history) {
    for (var b : bookings) {
      String source = security.getName() + " " + report.date(b.date());
      if (security.getActiveFromDate() != null && b.date().isBefore(security.getActiveFromDate())
          || security.getActiveToDate() != null && b.date().isAfter(security.getActiveToDate())) {
        report.report(false, source, PpFindingCode.INACTIVE);
      }
      var close = history.floorEntry(b.date());
      if (close == null) {
        report.report(false, source, PpFindingCode.BEFORE_PRICE);
      }
      if (b.hasTradePrice()) {
        ratios.add(new Ratio(b.id(), b.date(), close == null || close.getValue() <= 0 ? null
            : b.grossValue(security.getCurrency()) / (b.shares() * close.getValue())));
      }
    }
  }

  private SplitFinding detect(Integer id, Instrument s, List<PpBooking> bookings, PpLedger.Diagnostic report,
      TreeMap<LocalDate, Double> closes) {
    var history = id == null ? List.<Securitysplit>of() : splits.findByIdSecuritycurrencyOrderBySplitDateAsc(id);
    s.events().stream().filter(e -> e.kind() == PpClientData.Event.Kind.STOCK_SPLIT)
        .filter(e -> history.stream().noneMatch(split -> split.getSplitDate().equals(e.date())))
        .forEach(e -> report.report(false, s.name() + " " + report.date(e.date()), PpFindingCode.SPLIT));
    SplitFinding finding = PpSplitDetector.detect(bookings, s.currency(), history, closes);
    if (finding.proposal() == null && finding.original() + finding.adjusted() + finding.undecided() > 0) {
      report.report(true, s.name(), PpFindingCode.UNDECIDED);
    }
    return finding;
  }

  private boolean visible(Security g, Integer tenant) {
    return g.getIdTenantPrivate() == null || Objects.equals(g.getIdTenantPrivate(), tenant);
  }

  private Candidate candidate(Security g, boolean proposed) {
    return new Candidate(g.getIdSecuritycurrency(), g.getName(), g.getCurrency(), proposed);
  }
}
