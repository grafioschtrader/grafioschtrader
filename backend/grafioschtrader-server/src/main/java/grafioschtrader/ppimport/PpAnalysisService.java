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
  private PpImportRates rates;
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
  /** Calendar days before a delivery within which a close still values it. */
  private static final int DELIVERY_CLOSE_DAYS = 10;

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
    var excluded = PpLayout.excluded(data, mapping);
    var source = PpLayout.included(data, excluded);
    data.rejections().forEach(r -> report.report(true, r.subject(), r.code()));
    data.notices().forEach(r -> report.report(false, r.subject(), r.code()));
    var relevant = new HashSet<>(excluded);
    var booked = source.bookings().stream().map(PpBooking::instrument).collect(Collectors.toSet());
    relevant.addAll(booked);
    source.watches().forEach(w -> relevant.addAll(w.members()));
    Map<String, Security> mapped = new HashMap<>();
    Map<String, List<Candidate>> candidates = new HashMap<>();
    for (var s : source.instruments()) {
      if (!relevant.contains(s.id()))
        continue;
      boolean watchOnly = !booked.contains(s.id()) && !excluded.contains(s.id());
      var choices = excluded.contains(s.id()) ? List.<Candidate>of()
          : candidates(user.getIdTenant(), s, selections.get(s.id()), watchOnly, report, data.fundCash());
      candidates.put(s.id(), choices);
      var id = choices.stream().filter(Candidate::proposed).map(Candidate::idSecuritycurrency).findFirst().orElse(null);
      if (id != null)
        mapped.put(s.id(), resolve(user.getIdTenant(), s.currencyOpen() ? null : s.currency(), id, watchOnly));
      else if (!watchOnly && !excluded.contains(s.id()))
        report.report(true, s.name(), PpFindingCode.UNRESOLVED);
    }
    if (!mapped.keySet().containsAll(selections.keySet()))
      throw PpFileReader.invalid("mapping");
    var required = PpCurrencyCompletion.required(source, mapped);
    java.util.function.ToIntFunction<String> digits = code -> precision.getOrDefault(code,
        BaseConstants.FID_STANDARD_FRACTION_DIGITS);
    var completed = completion(digits, source, mapped, mapping).complete(source, mapped, rates.existing(required),
        deliveryCloses(source, mapped));
    deliveryValues(source, completed, report);
    var ledger = new PpLedger(completed, tenant.getCurrency(), tenant.getClosedUntil(), calendar, digits, report);
    required.forEach(r -> ledger.pairs.add(r.pair().from() + "/" + r.pair().to()));
    if (data.fundCash()) {
      for (var b : source.bookings()) {
        var security = mapped.get(b.instrument());
        if (security != null && !b.currency().equals(security.getCurrency()) && b.gross() == null)
          report.report(false, b.id(), PpFindingCode.PRICE_CONVERTED);
      }
    }
    var existing = portfolios.findByIdTenantOrderByName(user.getIdTenant()).stream().map(p -> p.getName()).toList();
    var proposals = new PpStructure(completed, existing, ledger, report).proposals(data.baseCurrency());
    var matches = completed.instruments().stream().filter(s -> relevant.contains(s.id()))
        .map(s -> match(s,
            ledger.byInstrument.getOrDefault(s.id(), List.of()).stream()
                .filter(b -> !completed.pending().contains(b.id())).toList(),
            report, mapped.get(s.id()), candidates.get(s.id()), !booked.contains(s.id()) && !excluded.contains(s.id()),
            data.fundCash()))
        .toList();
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
      extras.plan(user, completed, mapped, shortfalls, report, today);
    }
    shortfalls.forEach(report::limit);
    return new PpAnalysisResult(format, data.version(), data.baseCurrency(), ledger.counts(), proposals, matches,
        missing, ignored, shortfalls, findings,
        options(locale, preview ? PpMappingOptions.derive(proposals, mapping, selfSettled(completed)) : null),
        data.zone().isBlank() ? null : data.zone());
  }

  /**
   * Depots of a funded source whose every booking names its cash account need no settlement account.
   *
   * @param data completed source
   * @return depot ids without settlement choice
   */
  private static java.util.Set<String> selfSettled(PpClientData data) {
    if (!data.fundCash())
      return java.util.Set.of();
    var named = new HashSet<String>();
    var unnamed = new HashSet<String>();
    data.bookings().stream().filter(b -> !b.depot().isBlank())
        .forEach(b -> (b.account().isBlank() ? unnamed : named).add(b.depot()));
    named.removeAll(unnamed);
    return named;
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
    if (!data.fundCash() && data.version() > LATEST_TESTED_VERSION) {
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

  private InstrumentMatch match(Instrument s, List<PpBooking> bookings, PpLedger.Diagnostic report, Security mapped,
      List<Candidate> candidates, boolean watchOnly, boolean funded) {
    Integer id = mapped == null ? null : mapped.getIdSecuritycurrency();
    boolean bond = !watchOnly && mapped != null && isBond(mapped);
    var ratios = new ArrayList<Ratio>();
    var closes = new TreeMap<LocalDate, Double>();
    if (mapped != null && !bookings.isEmpty()) {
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
        detect(id, s, bookings, report, closes, funded), bond, ratios, watchOnly, funded ? s.feed() : null, funded,
        s.currencyOpen(), s.exchange());
  }

  private List<Candidate> candidates(Integer tenant, Instrument s, Integer selected, boolean watchOnly,
      PpLedger.Diagnostic report, boolean funded) {
    var candidates = new ArrayList<Candidate>();
    if (selected != null) {
      candidates.add(candidate(resolve(tenant, s.currencyOpen() ? null : s.currency(), selected, watchOnly), true));
    } else if (s.noProposal()) {
      report.report(false, s.name(), PpFindingCode.NO_PROPOSAL);
    } else if (s.currencyOpen() && !s.isin().isBlank()) {
      openCandidates(tenant, s, watchOnly, candidates);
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
    }
    if (selected == null && !s.noProposal() && s.target().isBlank() && !s.ticker().isBlank()
        && (s.isin().isBlank() || funded) && candidates.stream().noneMatch(Candidate::proposed)) {
      if (!s.connectorId().isBlank()) {
        var listings = securities.findByConnectorSymbol(s.connectorId(), s.ticker(), s.currency(), tenant);
        for (var g : listings) {
          boolean eligible = !g.isMarginInstrument() && g.getAssetClass()
              .getSpecialInvestmentInstrument() != SpecialInvestmentInstruments.NON_INVESTABLE_INDICES;
          candidates.add(candidate(g, listings.size() == 1 && eligible));
        }
      }
      if (candidates.stream().anyMatch(Candidate::proposed))
        return candidates;
      String ticker = funded ? s.ticker().split("[.]", 2)[0] : s.ticker();
      // Several listings may share ticker and currency, so every match is offered as a hint.
      for (Security hint : securities.findByTickerSymbol(ticker)) {
        if ((s.currencyOpen() || hint.getCurrency().equalsIgnoreCase(s.currency())) && visible(hint, tenant)
            && candidates.stream().noneMatch(c -> c.idSecuritycurrency() == hint.getIdSecuritycurrency()))
          candidates.add(candidate(hint, false));
      }
    }
    return candidates;
  }

  /**
   * Collect every visible listing with the ISIN for an instrument whose currency the source leaves open. A single
   * eligible listing is proposed; of several, the one in the proposed currency is, and the others stay hints.
   */
  private void openCandidates(Integer tenant, Instrument s, boolean watchOnly, List<Candidate> candidates) {
    var listings = securities.findByIsin(s.isin()).stream().filter(g -> visible(g, tenant)).toList();
    var eligible = listings.stream().filter(g -> watchOnly || !g.isMarginInstrument()
        && g.getAssetClass().getSpecialInvestmentInstrument() != SpecialInvestmentInstruments.NON_INVESTABLE_INDICES)
        .toList();
    Security proposed = eligible.size() == 1 ? eligible.getFirst()
        : eligible.stream().filter(g -> g.getCurrency().equals(s.currency())).findFirst().orElse(null);
    listings.forEach(g -> candidates.add(candidate(g, g == proposed)));
  }

  /**
   * Currency completion with the rules for sources that leave the quote currency or a delivery value open.
   *
   * @param digits  currency precision
   * @param source  included bookings
   * @param mapped  GT securities by instrument
   * @param mapping editor choices of split basis and bond denomination, null before the first edit
   * @return completion for this source
   */
  PpCurrencyCompletion completion(java.util.function.ToIntFunction<String> digits, PpClientData source,
      Map<String, Security> mapped, PpImportMapping mapping) {
    Map<String, PpImportMapping.Selection> choices = new HashMap<>();
    if (mapping != null && mapping.securities() != null)
      mapping.securities().stream().filter(Objects::nonNull).forEach(c -> choices.put(c.uuid(), c));
    Map<String, List<Securitysplit>> history = new HashMap<>();
    return new PpCurrencyCompletion(digits, PpCurrencyCompletion.OPEN_CURRENCY).valuing(b -> {
      var security = mapped.get(b.instrument());
      var choice = choices.get(b.instrument());
      double shares = security != null && isBond(security) && choice != null
          && choice.bond() == PpBondDenomination.NOMINAL ? b.shares() / 100 : b.shares();
      if (security == null || choice != null && choice.split() == PpSplitBasis.ADJUSTED)
        return shares;
      var splitsOf = history.computeIfAbsent(b.instrument(),
          _ -> splits.findByIdSecuritycurrencyOrderBySplitDateAsc(security.getIdSecuritycurrency()));
      return shares * Securitysplit.calcSplitFatorForFromDate(splitsOf, b.date());
    });
  }

  /**
   * Load the split-adjusted close of each valueless delivery: that of its day, or the last one within ten days before.
   * A security whose exchange keeps no market value gets none, so its delivery stays without value and is an error.
   */
  Map<PpCurrencyCompletion.SecurityDay, Double> deliveryCloses(PpClientData source, Map<String, Security> mapped) {
    Map<PpCurrencyCompletion.SecurityDay, Double> prices = new HashMap<>();
    for (var b : source.bookings()) {
      var security = mapped.get(b.instrument());
      if (!PpCurrencyCompletion.valueless(b) || security == null
          || security.getStockexchange() != null && security.getStockexchange().isNoMarketValue())
        continue;
      quotes
          .findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc(security.getIdSecuritycurrency(), b.date())
          .filter(q -> !q.getDate().isBefore(b.date().minusDays(DELIVERY_CLOSE_DAYS)))
          .ifPresent(q -> prices.put(new PpCurrencyCompletion.SecurityDay(b.instrument(), b.date()), q.getClose()));
    }
    return prices;
  }

  private static void deliveryValues(PpClientData source, PpClientData completed, PpLedger.Diagnostic report) {
    var valueless = source.bookings().stream().filter(PpCurrencyCompletion::valueless).map(PpBooking::id)
        .collect(Collectors.toSet());
    completed.bookings().stream().filter(b -> valueless.contains(b.id()) && b.amount() != 0)
        .forEach(b -> report.report(false, b.id() + " " + report.date(b.date()), PpFindingCode.PQ_DELIVERY_VALUE));
  }

  /**
   * Look up and validate a tenant-visible security.
   *
   * @param tenant    tenant id
   * @param currency  required quote currency, null when the source leaves it open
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
   * @param currency  expected quote currency, null to accept any
   * @param watchOnly whether to permit non-tradable instruments
   * @return the validated security
   * @throws grafiosch.exceptions.DataViolationException if absent, in another currency or unsuitable for trading
   */
  static Security requireEligible(Security security, String currency, boolean watchOnly) {
    if (security == null || currency != null && !currency.equals(security.getCurrency())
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
      TreeMap<LocalDate, Double> closes, boolean funded) {
    var history = id == null ? List.<Securitysplit>of() : splits.findByIdSecuritycurrencyOrderBySplitDateAsc(id);
    s.events().stream().filter(e -> e.kind() == PpClientData.Event.Kind.STOCK_SPLIT)
        .filter(e -> history.stream().noneMatch(split -> split.getSplitDate().equals(e.date())))
        .forEach(e -> report.report(false, s.name() + " " + report.date(e.date()), PpFindingCode.SPLIT));
    SplitFinding finding = PpSplitDetector.detect(bookings, s.currency(), history, closes);
    if (funded) {
      if (finding.proposal() == PpSplitBasis.ADJUSTED)
        report.report(false, s.name(), PpFindingCode.SPLIT_ADJUSTED);
      if (finding.proposal() == null)
        return new SplitFinding(finding.original(), finding.adjusted(), finding.undecided(), PpSplitBasis.ORIGINAL);
    }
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
