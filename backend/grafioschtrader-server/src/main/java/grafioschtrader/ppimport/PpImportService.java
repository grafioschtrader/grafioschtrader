package grafioschtrader.ppimport;

import static grafioschtrader.config.LimitKeyConfig.*;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.BaseConstants;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.security.UserAuthentication;
import grafiosch.service.EntityLimitService;
import grafioschtrader.GlobalConstants;
import grafioschtrader.dto.CashAccountTransfer;
import grafioschtrader.dto.PpAnalysisResult.Finding;
import grafioschtrader.dto.PpImportMapping;
import grafioschtrader.dto.PpImportMapping.Group;
import grafioschtrader.dto.PpImportReport;
import grafioschtrader.dto.PpImportReport.Row;
import grafioschtrader.entities.*;
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;
import grafioschtrader.ppimport.PpImportPlanner.Leg;
import grafioschtrader.ppimport.PpImportPlanner.Market;
import grafioschtrader.ppimport.PpImportPlanner.PpPlannedBooking;
import grafioschtrader.repository.*;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.PpFindingCode;
import grafioschtrader.types.PpRowStatus;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** Rebuilds every decision for the current principal. Only the shared rate preparation can outlive a dry run. */
@Service
public class PpImportService {
  private static final Logger log = LoggerFactory.getLogger(PpImportService.class);
  /** Bound validation work and report size when a broken sequence causes cascading errors. */
  private static final int MAX_DRY_RUN_ERRORS = 200;
  private static final Set<String> BALANCE_ERRORS = Set.of("units.less.zero", "dividend.units.exceeds",
      "gt.cashaccount.overdraft.not.allowed");
  /** Bound the number of managed legs between flushes for large portfolios. */
  private static final int FLUSH_INTERVAL = 50;
  @PersistenceContext
  private EntityManager entityManager;
  @Autowired
  private PlatformTransactionManager manager;
  @Autowired
  private PpDryRunProof proofs;
  @Autowired
  private ImportFileReader reader;
  @Autowired
  private PpAnalysisService analysis;
  @Autowired
  private PpWatchlistsAndPrices extras;
  @Autowired
  private PpImportRates rates;
  @Autowired
  private GlobalparametersService parameters;
  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private PortfolioJpaRepository portfolios;
  @Autowired
  private SecurityaccountJpaRepository depots;
  @Autowired
  private CashaccountJpaRepository cash;
  @Autowired
  private TradingPlatformPlanJpaRepository plans;
  @Autowired
  private SecuritysplitJpaRepository splits;
  @Autowired
  private TransactionJpaRepository transactions;
  @Autowired
  private EntityLimitService limits;
  @Autowired
  private MessageSource messages;
  @Autowired
  private PpImportOwners owners;
  @Autowired
  private PpRequestBudget budget;

  /**
   * Verify the receipt before any import side effects and recheck all choices against current tenant data.
   *
   * @param content      uploaded export file
   * @param password     optional password for encrypted files
   * @param mapping      decisions from the mapping editor
   * @param dryRun       whether to roll back even a successful transaction
   * @param verification single-use receipt required for the final write
   * @return localized report with committed ids or a receipt after a successful rehearsal
   * @throws SecurityException      if the caller cannot write to a tenant
   * @throws DataViolationException if the receipt or file is invalid
   */
  public PpImportReport execute(byte[] content, String password, PpImportMapping mapping, boolean dryRun,
      String verification) {
    User user = writer();
    var context = ImportContext.current(user, parameters);
    String file = PpDryRunProof.fileDigest(content);
    if (!dryRun) {
      consume(user, verification, file, mapping, context);
    }
    return run(user, reader.read(content, password, context), mapping, dryRun, context, file, PpImportProgress.NONE);
  }

  /**
   * The authenticated user, who must be able to write to the tenant the user acts for.
   *
   * @return the caller
   * @throws SecurityException for read-only access or a missing tenant
   */
  public User writer() {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (user.isTenantAccessReadOnly() || user.getIdTenant() == null) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    return user;
  }

  /**
   * Claim the receipt of a successful dry run for the same file, choices and zone.
   *
   * @throws DataViolationException if the receipt is missing, expired, reused or mismatched
   */
  void consume(User user, String verification, String file, PpImportMapping mapping, ImportContext context) {
    proofs.consume(verification, user.getIdUser(), user.getIdTenant(), file, mapping, context.zone().getId());
  }

  /**
   * Accept a background check or import inside its upload request: charge the daily allowance of a check or claim the
   * receipt of an import, then decrypt, unpack and parse the file once to report a broken file at once. The ticket
   * retains only the payload; the password and the uploaded array are not referenced by it.
   *
   * @param user         submitter with write access
   * @param content      uploaded bytes
   * @param password     optional decryption password
   * @param mapping      choices for the file
   * @param dryRun       whether to roll back even a successful transaction
   * @param verification receipt of the successful check, required for an import
   * @return payload and work for {@link PpImportJobs}
   * @throws DataViolationException          if the receipt or the file is invalid
   * @throws LimitEntityTransactionException if the daily allowance is exhausted
   */
  public PpImportJobs.Ticket admit(User user, byte[] content, String password, PpImportMapping mapping, boolean dryRun,
      String verification) {
    var context = ImportContext.current(user, parameters);
    String file = PpDryRunProof.fileDigest(content);
    if (dryRun) {
      budget.reserve(user);
    } else {
      consume(user, verification, file, mapping, context);
    }
    var payload = reader.unpack(content, password);
    try {
      reader.read(payload, context);
    } catch (RuntimeException ex) {
      payload.erase();
      throw ex;
    }
    var owner = PpImportJobs.Owner.of(user);
    return new PpImportJobs.Ticket(payload, context.locale(),
        progress -> runJob(owner, payload, mapping, dryRun, context, file, progress));
  }

  /**
   * Run a background import for the user and tenant that submitted it. The worker has no request, so the user is loaded
   * and authorized again, and a fresh authentication is bound for the repositories and limit checks.
   *
   * @param owner    user, tenant and credentials version captured at submission
   * @param payload  decrypted content retained since the upload
   * @param mapping  choices of the submission
   * @param dryRun   whether to roll back even a successful transaction
   * @param context  calendar, currencies and language captured at submission
   * @param file     digest of the original upload, for the receipt of a dry run
   * @param progress receives the number of planned and saved source bookings
   * @return localized report, as of the synchronous endpoints
   * @throws SecurityException if the user lost write access to the tenant or changed credentials
   */
  PpImportReport runJob(PpImportJobs.Owner owner, ImportFileReader.Payload payload, PpImportMapping mapping,
      boolean dryRun, ImportContext context, String file, PpImportProgress progress) {
    User user = owners.reload(owner);
    SecurityContextHolder.getContext().setAuthentication(new UserAuthentication(user));
    try {
      return run(writer(), reader.read(payload, context), mapping, dryRun, context, file, progress);
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private PpImportReport run(User user, ImportDocument document, PpImportMapping mapping, boolean dryRun,
      ImportContext context, String file, PpImportProgress progress) {
    var run = new Run(user, document.data(), dryRun, context, progress);
    try {
      run.prepare(document.format(), mapping);
      if (run.failed()) {
        return run.report(false, null);
      }
      new TransactionTemplate(manager).executeWithoutResult(status -> {
        try {
          run.persist();
        } catch (DataViolationException | GeneralNotTranslatedWithArgumentsException
            | LimitEntityTransactionException ex) {
          run.failure(ex);
        } catch (Exception ex) {
          log.error("Unexpected failure while persisting a portfolio import", ex);
          run.failure(ex);
        }
        if (dryRun || run.failed()) {
          status.setRollbackOnly();
        }
      });
      boolean success = !run.failed();
      return run.report(success,
          dryRun && success ? proofs.issue(user.getIdUser(), user.getIdTenant(), file, mapping, context.zone().getId())
              : null);
    } catch (DataViolationException | GeneralNotTranslatedWithArgumentsException | LimitEntityTransactionException ex) {
      run.failure(ex);
      return run.report(false, null);
    } catch (RuntimeException ex) {
      log.error("Unexpected failure preparing or completing a portfolio import", ex);
      run.failure(ex);
      return run.report(false, null);
    }
  }

  /** All mutable state belongs to one request, including the rollback report. */
  private final class Run {
    private final LocalDate today;
    private final ImportContext context;
    private final PpDiagnostics diagnostics;
    private final User user;
    private final Integer tenant;
    private final Locale locale;
    private PpClientData data;
    private final boolean dryRun;
    private final List<Finding> findings = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private final Map<Group, Portfolio> created = new HashMap<>();
    private final Map<String, Security> securities = new HashMap<>();
    private final Set<String> watchOnly = new HashSet<>();
    private List<Integer> watchlistIds = List.of();
    private int priceCount;
    private final Map<String, Securityaccount> depotAccounts = new HashMap<>();
    private final Map<String, Cashaccount> accounts = new HashMap<>();
    private final Set<String> failedAccounts = new HashSet<>();
    private PpLayout layout;
    private PpImportPlanner planner;
    PpImportRates.Rates fx;
    private Market market;
    private int errors;
    private final PpImportProgress progress;

    private Run(User user, PpClientData data, boolean dryRun, ImportContext context, PpImportProgress progress) {
      this.context = context;
      this.progress = progress;
      this.today = context.today();
      this.user = user;
      this.tenant = user.getIdTenant();
      this.locale = user.createAndGetJavaLocale();
      this.diagnostics = new PpDiagnostics(messages, locale, findings);
      this.data = data;
      this.dryRun = dryRun;
    }

    private void prepare(String format, PpImportMapping mapping) {
      if (data.bookings().isEmpty()) {
        throw PpFileReader.invalid("empty");
      }
      Map<String, Integer> ids = new HashMap<>();
      PpLayout.require(mapping != null && mapping.securities() != null);
      var excluded = PpLayout.excluded(data, mapping);
      for (var s : mapping.securities()) {
        if (s.excluded())
          continue;
        PpLayout.require(s.uuid() != null && s.idSecuritycurrency() != null && !excluded.contains(s.uuid()));
        ids.put(s.uuid(), s.idSecuritycurrency());
      }
      var result = analysis.analyze(user, format, data, ids, false, mapping, today);
      for (var b : data.bookings()) {
        if (excluded.contains(b.instrument()))
          rows.add(new Row(b.id(), b.date(), data.sourceType(b), b.instrument(), "", PpRowStatus.EXCLUDED, null));
      }
      data = PpLayout.included(data, excluded);
      layout = new PpLayout(data, result, mapping, context.currencies());
      // Re-evaluate component-dependent findings after merges and choices. Limits use the merged row counts.
      var deferred = EnumSet.of(PpFindingCode.LIMIT, PpFindingCode.MULTIPLE, PpFindingCode.UNDECIDED,
          PpFindingCode.PAIR, PpFindingCode.DIVIDEND_NO_SECURITYACCOUNT, PpFindingCode.DIVIDEND_NO_HOLDING,
          PpFindingCode.RATE_OPEN, PpFindingCode.FUNDING);
      for (var f : result.findings()) {
        if (!deferred.contains(f.code())) {
          findings.add(f);
        }
      }
      if (failed()) {
        return;
      }
      var owner = tenants.findById(tenant).orElseThrow();
      checkLimits(data.bookings().stream().mapToInt(b -> PpImportPlanner.legCount(b.kind())).sum());
      Map<String, List<Securitysplit>> history = new HashMap<>();
      for (var s : result.securities()) {
        if (excluded.contains(s.uuid()))
          continue;
        Integer id = ids.get(s.uuid());
        if (s.watchOnly()) {
          watchOnly.add(s.uuid());
          if (id == null) {
            continue;
          }
        } else {
          history.put(s.uuid(), splits.findByIdSecuritycurrencyOrderBySplitDateAsc(id));
        }
        securities.put(s.uuid(), analysis.resolve(tenant, s.currencyOpen() ? null : s.currency(), id, s.watchOnly()));
      }
      fx = rates.prepare(data, layout, owner.getCurrency(), securities, dryRun);
      market = new Market(owner.getCostBasisMethod(), parameters.getCurrencyPrecision(), history, fx.closes());
      data = analysis.completion(market::digits, data, securities, mapping).complete(data, securities, fx.closes(),
          analysis.deliveryCloses(data, securities));
      if (!data.pending().isEmpty())
        throw PpFileReader.invalid("currencypair.no.rate");
      planner = PpImportPlanner.plan(data, layout, market);
      fx.check(planner, diagnostics);
      if (planner.completion != null)
        for (var a : data.accounts()) {
          if (!planner.completion.summary(a.id()).equals(PpCashCompletion.EMPTY))
            diagnostics.report(false, a.name(), PpFindingCode.FUNDING);
        }
      warnings();
    }

    private void warnings() {
      var time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withLocale(locale);
      planner.operations.stream().map(PpPlannedBooking::source).filter(b -> planner.deferredTransfers.contains(b.id()))
          .forEach(b -> diagnostics.report(false, b.id() + " " + time.format(b.time()), PpFindingCode.TRANSFER_TIME));
      for (var security : securities.values()) {
        if (security.getActiveToDate() != null && security.getActiveToDate().isBefore(today)
            && planner.open(security.getIdSecuritycurrency())) {
          diagnostics.report(false, security.getName(), PpFindingCode.EXPIRED);
        }
      }
      for (var depot : data.depots()) {
        var counts = layout.cash.entrySet().stream()
            .filter(e -> layout.owners.get(e.getKey()) == layout.owners.get(depot.id()))
            .collect(Collectors.groupingBy(Map.Entry::getValue, Collectors.counting()));
        var choice = layout.depots.get(depot.id());
        counts.forEach((currency, count) -> {
          if (count > 1 && (choice.connected() == null
              || choice.connected().stream().noneMatch(id -> layout.cash.get(id).equals(currency)))) {
            diagnostics.report(false, depot.name() + " " + currency, PpFindingCode.MULTIPLE);
          }
        });
      }
    }

    private void checkLimits(int count) {
      if (!limits.fitsWithinLimit(user, KEY_PORTFOLIO, null, layout.roots.size())
          || !limits.fitsWithinLimit(user, KEY_CASH_ACCOUNT, null, layout.cash.size())
          || !limits.fitsWithinLimit(user, KEY_SECURITY_ACCOUNT, null, layout.depots.size())) {
        throw PpFileReader.invalid("limit");
      }
      transactions.throwWhenTransactionLimitReached(tenant, count);
    }

    private void persist() throws Exception {
      tenants.lockMonitoringTenant(tenant).orElseThrow();
      checkLimits(planner.operations.stream().mapToInt(o -> o.legs().size()).sum());
      securities.replaceAll(
          (uuid, s) -> analysis.resolve(tenant, s.getCurrency(), s.getIdSecuritycurrency(), watchOnly.contains(uuid)));
      var shortfalls = new ArrayList<grafioschtrader.dto.PpAnalysisResult.Shortfall>();
      var plan = extras.plan(user, data, securities, shortfalls, diagnostics, today);
      shortfalls.forEach(diagnostics::limit);
      if (failed()) {
        return;
      }
      watchlistIds = extras.save(user, plan);
      priceCount = plan.prices().size();
      var taken = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
      portfolios.findByIdTenantOrderByName(tenant).forEach(p -> taken.add(p.getName()));
      for (var group : layout.roots) {
        var portfolio = new Portfolio(tenant,
            PpStructure.unique(group.name(), taken, GlobalConstants.FIELD_SIZE_MAX_Portfolio_Name), group.currency());
        portfolio.setCostBasisMethod(group.method());
        created.put(group, portfolios.saveOnlyAttributes(portfolio, null, null));
      }
      createAccounts();
      int pending = 0, done = 0;
      progress.total(planner.operations.size());
      for (var operation : planner.operations) {
        if (!save(operation)) {
          return;
        }
        progress.completed(++done);
        // Repository validation queries auto-flush. Bound dirty checking without committing a partial import.
        pending += operation.legs().size();
        if (pending >= FLUSH_INTERVAL) {
          entityManager.flush();
          entityManager.clear();
          pending = 0;
        }
      }
      closeRetiredAccounts();
      transactions.flush();
    }

    private void closeRetiredAccounts() throws Exception {
      // Keep the imported instances as detached edits. The validators need an unchanged managed original.
      entityManager.flush();
      entityManager.clear();
      for (var a : data.accounts()) {
        if (a.retired() && planner.last.containsKey(a.id())) {
          var edit = accounts.get(a.id());
          var existing = cash.findById(edit.getId()).orElseThrow();
          edit.setActiveToDate(planner.last.get(a.id()));
          cash.saveOnlyAttributes(edit, existing, Set.of(PropertyAlwaysUpdatable.class));
        }
      }
      for (var d : data.depots()) {
        if (d.retired() && planner.last.containsKey(d.id())) {
          var edit = depotAccounts.get(d.id());
          var existing = depots.findById(edit.getId()).orElseThrow();
          edit.setActiveToDate(planner.last.get(d.id()));
          depots.saveOnlyAttributes(edit, existing, Set.of(PropertyAlwaysUpdatable.class));
        }
      }
    }

    private void createAccounts() throws Exception {
      for (var d : data.depots()) {
        var depot = new Securityaccount(layout.names.get(d.id()), created.get(layout.owners.get(d.id())));
        depot.setIdTenant(tenant);
        depot.setNote(trim(d.note()));
        depot.setTradingPlatformPlan(plans.findById(layout.depots.get(d.id()).plan()).orElseThrow());
        depotAccounts.put(d.id(), depots.saveOnlyAttributes(depot, null, null));
      }
      for (var a : data.accounts()) {
        var account = new Cashaccount(layout.names.get(a.id()), 0d, a.currency(),
            created.get(layout.owners.get(a.id())));
        account.setIdTenant(tenant);
        account.setNote(trim(a.note()));
        if (planner.overdraft.contains(a.id())) {
          account.setBorrowingRate(0d);
        }
        if (layout.connected.containsKey(a.id())) {
          account.setConnectIdSecurityaccount(depotAccounts.get(layout.connected.get(a.id())).getId());
        }
        accounts.put(a.id(), cash.saveOnlyAttributes(account, null, null));
      }
    }

    private boolean save(PpPlannedBooking operation) {
      var b = operation.source();
      boolean transfer = b.kind() == Kind.CASH_TRANSFER;
      try {
        if (transfer) {
          var pair = new CashAccountTransfer(transaction(operation, operation.legs().getFirst()),
              transaction(operation, operation.legs().getLast()));
          transactions.updateCreateCashaccountTransfer(pair, null);
        } else {
          for (var leg : operation.legs()) {
            transactions.saveOnlyAttributesFormImport(transaction(operation, leg), null);
          }
        }
        rows.add(row(operation, PpRowStatus.OK, null));
        return true;
      } catch (DataViolationException | GeneralNotTranslatedWithArgumentsException
          | LimitEntityTransactionException ex) {
        boolean consequence = ex instanceof DataViolationException validation
            && validation.getDataViolation().stream().anyMatch(v -> BALANCE_ERRORS.contains(v.getMessageKey()))
            && operation.legs().stream().anyMatch(
                l -> failedAccounts.contains(l.account()) || l.depot() != null && failedAccounts.contains(l.depot()));
        operation.legs().forEach(l -> {
          failedAccounts.add(l.account());
          if (l.depot() != null) {
            failedAccounts.add(l.depot());
          }
        });
        rows.add(row(operation, consequence ? PpRowStatus.CONSEQUENTIAL : PpRowStatus.ERROR, translated(ex)));
        errors++;
        return dryRun && !transfer && errors < MAX_DRY_RUN_ERRORS && ex instanceof DataViolationException;
      }
    }

    private Transaction transaction(PpPlannedBooking operation, Leg leg) {
      var b = operation.source();
      var account = entityManager.find(Cashaccount.class, accounts.get(leg.account()).getId());
      var t = new Transaction(account, leg.type() == TransactionType.FEE ? -leg.amount() : leg.amount(), leg.type(),
          b.time());
      t.setIdTenant(tenant);
      String prefix = switch (b.kind()) {
      case TAX, TAX_REFUND, INBOUND_DELIVERY, OUTBOUND_DELIVERY, SECURITY_TRANSFER -> data.notePrefix() + " " + b.kind()
          + " ";
      default -> "";
      };
      t.setNote(leg.funding() ? data.notePrefix() + " FUNDING" : trim(prefix + b.note()));
      if (leg.depot() != null) {
        t.setIdSecurityaccount(depotAccounts.get(leg.depot()).getId());
      }
      if (leg.units() != 0) {
        t.setSecuritycurrency(entityManager.find(Security.class, securities.get(b.instrument()).getId()));
        t.setUnits(leg.units());
        t.setQuotation(leg.quotation());
        t.setExDate(b.exDate());
        t.setAcceptableRoundingStep(Math.pow(10, -market.digits(account.getCurrency())));
      }
      if (leg.pair() != null) {
        t.setIdCurrencypair(fx.ids().get(leg.pair()));
        t.setCurrencyExRate(leg.rate());
      }
      if (leg.tax() != 0) {
        t.setTaxCost(leg.tax());
      }
      if (leg.fee() != 0) {
        t.setTransactionCost(leg.fee());
      }
      return t;
    }

    private Row row(PpPlannedBooking operation, PpRowStatus status, String message) {
      var b = operation.source();
      String types = operation.legs().stream().map(l -> l.type().name()).collect(Collectors.joining(" + "));
      var security = securities.get(b.instrument());
      return new Row(b.id(), b.date(), data.sourceType(b), security == null ? null : security.getName(), types, status,
          message);
    }

    private String text(String key) {
      return messages.getMessage("gt.ppimport." + key, null, locale);
    }

    private String translated(Exception ex) {
      if (ex instanceof DataViolationException violation) {
        return violation.getDataViolation().stream()
            .map(v -> messages.getMessage(v.getMessageKey(), v.getData(), text("failed"), locale))
            .collect(Collectors.joining(" "));
      }
      if (ex instanceof GeneralNotTranslatedWithArgumentsException business) {
        return messages.getMessage(business.getMessageKey(), business.getArguments(), text("failed"), locale);
      }
      return ex instanceof LimitEntityTransactionException ? text("limit") : text("failed");
    }

    private void failure(Exception ex) {
      findings.add(new Finding(true, "", translated(ex)));
    }

    private boolean failed() {
      return errors > 0 || findings.stream().anyMatch(Finding::error);
    }

    private PpImportReport report(boolean success, String verification) {
      var ids = success && !dryRun ? created.values().stream().map(Portfolio::getId).toList() : List.<Integer>of();
      return new PpImportReport(success, dryRun, ids, rows, findings, success && !dryRun ? watchlistIds : List.of(),
          success ? priceCount : 0, verification, completedAccounts());
    }

    private List<grafioschtrader.dto.PpAnalysisResult.AccountRow> completedAccounts() {
      if (planner == null || planner.completion == null)
        return List.of();
      return data.accounts().stream()
          .map(a -> new grafioschtrader.dto.PpAnalysisResult.AccountRow(a.id(), layout.names.get(a.id()), false,
              a.currency(), planner.balances.getOrDefault(a.id(), 0d), planner.overdraft.contains(a.id()), a.retired(),
              null, data.platforms().get(a.id()), planner.completion.summary(a.id())))
          .toList();
    }
  }

  private static String trim(String note) {
    return note.length() <= BaseConstants.FID_MAX_LETTERS ? note : note.substring(0, BaseConstants.FID_MAX_LETTERS);
  }
}
