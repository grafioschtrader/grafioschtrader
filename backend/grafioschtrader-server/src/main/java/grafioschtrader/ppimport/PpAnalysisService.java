package grafioschtrader.ppimport;

import static grafioschtrader.config.LimitKeyConfig.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.BaseConstants;
import grafiosch.dto.LimitKey;
import grafiosch.entities.User;
import grafiosch.service.EntityLimitService;
import grafioschtrader.dto.PpAnalysisResult;
import grafioschtrader.dto.PpAnalysisResult.*;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.ppimport.PpClientData.Instrument;
import grafioschtrader.ppimport.PpClientData.PpBooking;
import grafioschtrader.repository.*;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.SpecialInvestmentInstruments;

/** Compares a single uploaded snapshot to the acting tenant and shared market data without creating missing data. */
@Service
public class PpAnalysisService {
  @Autowired private TenantJpaRepository tenants;
  @Autowired private PortfolioJpaRepository portfolios;
  @Autowired private TradingDaysPlusJpaRepository days;
  @Autowired private TradingPlatformPlanJpaRepository plans;
  @Autowired private CurrencypairJpaRepository pairs;
  @Autowired private SecurityJpaRepository securities;
  @Autowired private SecuritysplitJpaRepository splits;
  @Autowired private HistoryquoteJpaRepository quotes;
  @Autowired private EntityLimitService limits;
  @Autowired private GlobalparametersService parameters;
  @Autowired private MessageSource messages;

  @Transactional(readOnly = true)
  public PpAnalysisResult analyze(User user, String format, PpClientData data) {
    var tenant = tenants.findById(user.getIdTenant()).orElseThrow();
    Locale locale = user.createAndGetJavaLocale();
    List<Finding> findings = new ArrayList<>();
    PpLedger.Diagnostic report = (error, source, key) ->
        findings.add(new Finding(error, source, label(key, locale)));
    var calendar = days.findAll().stream().map(TradingDaysPlus::getTradingDate).collect(Collectors.toSet());
    var precision = parameters.getCurrencyPrecision();
    var ledger = new PpLedger(data, tenant.getCurrency(), tenant.getClosedUntil(), calendar,
        code -> precision.getOrDefault(code, BaseConstants.FID_STANDARD_FRACTION_DIGITS), report);
    var existing = portfolios.findByIdTenantOrderByName(user.getIdTenant()).stream().map(p -> p.getName()).toList();
    var proposals = new PpStructure(data, existing, ledger, report).proposals(data.baseCurrency());
    var matches = data.instruments().stream().filter(s -> ledger.byInstrument.containsKey(s.id()))
        .map(s -> match(user.getIdTenant(), s, ledger.byInstrument.get(s.id()), report)).toList();
    var missing = ledger.pairs.stream().filter(pair -> {
      String[] codes = pair.split("/", 2);
      return pairs.findByFromCurrencyAndToCurrency(codes[0], codes[1]) == null;
    }).toList();
    missing.forEach(pair -> report.report(false, pair, "pair"));
    var ignored = data.ignored().entrySet().stream().filter(e -> e.getValue() > 0)
        .map(e -> new Count(label(e.getKey(), locale), e.getValue())).toList();
    warnings(data, report, ignored);
    List<Shortfall> shortfalls = new ArrayList<>();
    check(user, KEY_PORTFOLIO, proposals.size(), shortfalls);
    check(user, KEY_CASH_ACCOUNT, data.accounts().size(), shortfalls);
    check(user, KEY_SECURITY_ACCOUNT, data.depots().size(), shortfalls);
    check(user, KEY_TRANSACTION, ledger.rows, shortfalls);
    shortfalls.forEach(s -> report.report(true, s.entity() + " " + s.required() + " / " + s.available(), "limit"));
    return new PpAnalysisResult(format, data.version(), data.baseCurrency(), ledger.counts(), proposals, matches,
        missing, ignored, shortfalls, findings);
  }

  private void warnings(PpClientData data, PpLedger.Diagnostic report, List<Count> ignored) {
    if (data.version() > 69) {
      report.report(false, Integer.toString(data.version()), "version");
    }
    if (data.bookings().isEmpty() && !(data.accounts().isEmpty() && data.depots().isEmpty()
        && data.instruments().isEmpty())) {
      report.report(false, "", "empty");
    }
    if (!data.depots().isEmpty() && plans.count() == 0) {
      report.report(true, "", "platform");
    }
    data.conversions().forEach((code, n) -> report.report(false, code + " × " + n, "minor"));
    ignored.forEach(c -> report.report(false, c.label() + " × " + c.count(), "ignored"));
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

  private InstrumentMatch match(Integer tenant, Instrument s, List<PpBooking> bookings, PpLedger.Diagnostic report) {
    var candidates = new ArrayList<Candidate>();
    if (s.target().isBlank() && !s.isin().isBlank()) {
      Security exact = securities.findByIsinAndCurrency(s.isin(), s.currency());
      if (exact != null) {
        if (!visible(exact, tenant)) {
          report.report(true, s.name(), "private");
        } else {
          boolean eligible = !exact.isMarginInstrument() && exact.getAssetClass().getSpecialInvestmentInstrument()
              != SpecialInvestmentInstruments.NON_INVESTABLE_INDICES;
          candidates.add(candidate(exact, eligible));
          if (!eligible) {
            report.report(true, s.name(), "ineligible");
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
    Integer id = candidates.stream().filter(Candidate::proposed).map(Candidate::idSecuritycurrency)
        .findFirst().orElse(null);
    if (id == null) {
      report.report(true, s.name(), "unresolved");
    }
    return new InstrumentMatch(s.id(), s.name(), s.currency(), s.isin(), s.ticker(), s.wkn(), s.target(),
        candidates, detect(id, s, bookings, report));
  }

  private SplitFinding detect(Integer id, Instrument s, List<PpBooking> bookings, PpLedger.Diagnostic report) {
    var history = id == null ? List.<Securitysplit>of()
        : splits.findByIdSecuritycurrencyOrderBySplitDateAsc(id);
    s.events().stream().filter(e -> e.kind() == PpWire.Event.Kind.STOCK_SPLIT)
        .filter(e -> history.stream().noneMatch(split -> split.getSplitDate().equals(e.date())))
        .forEach(e -> report.report(false, s.name() + " " + e.date(), "split"));
    var closes = new TreeMap<LocalDate, Double>();
    if (!history.isEmpty()) {
      LocalDate first = bookings.getFirst().date();
      LocalDate last = bookings.getLast().date();
      quotes.findByIdSecuritycurrencyAndDateBetweenOrderByDate(id, first.minusDays(10), last)
          .forEach(q -> closes.put(q.getDate(), q.getClose()));
    }
    SplitFinding finding = PpSplitDetector.detect(bookings, s.currency(), history, closes);
    if (finding.proposal() == null && finding.original() + finding.adjusted() + finding.undecided() > 0) {
      report.report(true, s.name(), "undecided");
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
