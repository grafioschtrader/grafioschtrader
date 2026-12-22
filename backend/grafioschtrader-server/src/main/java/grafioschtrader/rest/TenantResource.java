package grafioschtrader.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import grafiosch.entities.TenantBase;
import grafiosch.entities.User;
import grafiosch.repository.TenantBaseCustom;
import grafiosch.rest.TenantBaseResource;
import grafiosch.rest.UpdateCreateJpaRepository;
import grafioschtrader.algo.SimulationDateBounds;
import grafioschtrader.algo.SimulationPreviewDto;
import grafioschtrader.algo.SimulationRunRequestDTO;
import grafioschtrader.algo.SimulationTenantCreateDTO;
import grafioschtrader.algo.SimulationTenantInfo;
import grafioschtrader.dto.FxObservationReport;
import grafioschtrader.dto.PerformanceReportSettings;
import grafioschtrader.dto.TaxStatementExportRequest;
import grafioschtrader.entities.AlgoEventLog;
import grafioschtrader.entities.AlgoSimulationResult;
import grafioschtrader.entities.Tenant;
import grafioschtrader.report.pdf.PerformanceReportSettingsService;
import grafioschtrader.report.pdf.ReportLogoService;
import grafioschtrader.repository.SimulationTenantService;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.service.AlgoHistoricalReplayService;
import grafioschtrader.service.FxObservationService;
import grafioschtrader.service.ReplayBenchmarkComparison;
import grafioschtrader.service.ReplayBenchmarkService;
import grafioschtrader.service.SimulationComparisonRow;
import grafioschtrader.service.SimulationComparisonService;
import grafioschtrader.service.SimulationRunEquityPoint;
import grafioschtrader.service.SimulationRunEventWindow;
import grafioschtrader.service.SimulationRunSettingsDto;
import grafioschtrader.types.TenantKindType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

@RestController
@RequestMapping(RequestGTMappings.TENANT_MAP)
@Tag(name = TenantBase.TABNAME, description = "Controller for tenant")
public class TenantResource extends TenantBaseResource<Tenant> {

  @Autowired
  private FxObservationService fxObservationService;

  @Operation(summary = "Observe the current tenant's paired cash-transfer FX rates against exact-date EOD closes")
  @GetMapping(value = "/fxobservations", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<FxObservationReport> fxObservations(
      @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return ResponseEntity.ok(fxObservationService.transfers(user.getIdTenant(), from, to));
  }

  @Autowired
  private TenantJpaRepository tenantJpaRepository;

  @Autowired
  private SimulationTenantService simulationTenantService;

  @Autowired
  private AlgoHistoricalReplayService replayService;

  @Autowired
  private ReplayBenchmarkService replayBenchmarkService;

  @Autowired
  private SimulationComparisonService simulationComparisonService;

  @Autowired
  private grafioschtrader.service.AlgoMonitoringService monitoring;

  @io.swagger.v3.oas.annotations.media.Schema(description = "Main-tenant monitoring assignment; null clears it")
  public record MonitoringAssignmentDto(Integer idAlgoTop) {
  }

  @Operation(summary = "Assign or clear the current main tenant's portfolio monitoring hierarchy")
  @PatchMapping(value = "/monitoring", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Tenant> assignMonitoring(@RequestBody MonitoringAssignmentDto request) {
    return ResponseEntity.ok(monitoring.assign(request.idAlgoTop()));
  }

  @GetMapping(produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Tenant> getTenantAndPortfolio() {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(tenantJpaRepository.getReferenceById(user.getIdTenant()), HttpStatus.OK);
  }

  @Override
  protected UpdateCreateJpaRepository<Tenant> getUpdateCreateJpaRepository() {
    return tenantJpaRepository;
  }

  @Operation(summary = "Change tenants currency and also in its each protfolio", description = "", tags = {
      TenantBase.TABNAME })
  @PatchMapping("/watchlistforperformance/{idWatchlist}")
  public ResponseEntity<Tenant> setWatchlistForPerformance(
      @Parameter(description = "ID of watchlist", required = true) @PathVariable Integer idWatchlist) {
    return new ResponseEntity<>(tenantJpaRepository.setWatchlistForPerformance(idWatchlist), HttpStatus.OK);
  }

  @Operation(summary = "Change tenants currency and also in its each protfolio", description = "", tags = {
      TenantBase.TABNAME })
  @PatchMapping("/currency/{currency}")
  public ResponseEntity<Tenant> changeCurrencyTenantAndPortfolios(
      @Parameter(description = "New currency", required = true) @PathVariable String currency) {
    return new ResponseEntity<>(tenantJpaRepository.changeCurrencyTenantAndPortfolios(currency), HttpStatus.OK);
  }

  @Operation(summary = "Create a simulation tenant from an AlgoTop strategy", tags = { TenantBase.TABNAME })
  @PostMapping(value = "/simulation", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Tenant> createSimulationTenant(@Valid @RequestBody SimulationTenantCreateDTO dto)
      throws Exception {
    return new ResponseEntity<>(simulationTenantService.createSimulationTenant(dto), HttpStatus.CREATED);
  }

  @Operation(summary = "Change a simulation environment", description = "The name can always be changed. The opening "
      + "definition only while no replay was run on the environment; a changed definition rebuilds the environment "
      + "under its existing ID, exactly as creating it would.", tags = { TenantBase.TABNAME })
  @PutMapping(value = "/simulation/{idTenant}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Tenant> updateSimulationTenant(
      @Parameter(description = "ID of the simulation tenant", required = true) @PathVariable Integer idTenant,
      @Valid @RequestBody SimulationTenantCreateDTO dto) throws Exception {
    return ResponseEntity.ok(simulationTenantService.updateSimulationTenant(idTenant, dto));
  }

  @Operation(summary = "Definition a simulation environment was created with", description = "Manual cash balances "
      + "are keyed by the cash accounts of the main tenant, so the creation dialog can be opened on them.", tags = {
          TenantBase.TABNAME })
  @GetMapping(value = "/simulation/{idTenant}/definition", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SimulationTenantCreateDTO> getSimulationDefinition(
      @Parameter(description = "ID of the simulation tenant", required = true) @PathVariable Integer idTenant) {
    return ResponseEntity.ok(simulationTenantService.getSimulationDefinition(idTenant));
  }

  @PostMapping(value = "/simulation/preview", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SimulationPreviewDto> previewSimulation(@Valid @RequestBody SimulationTenantCreateDTO dto) {
    return ResponseEntity.ok(simulationTenantService.previewSimulation(dto));
  }

  @Operation(summary = "Dates that limit what an environment of this hierarchy can evaluate", description = "Reports the first day on which every instrument of the linked watchlist has price data, and the first "
      + "transaction of the portfolio. Both are informational: an earlier opening date remains allowed, because "
      + "opening with cash alone before any price data is a legitimate starting point.", tags = { TenantBase.TABNAME })
  @GetMapping(value = "/simulation/bounds/{idAlgoTop}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SimulationDateBounds> getSimulationDateBounds(@PathVariable final Integer idAlgoTop,
      @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) final LocalDate openingDate) {
    return new ResponseEntity<>(simulationTenantService.getSimulationDateBounds(idAlgoTop, openingDate), HttpStatus.OK);
  }

  @Operation(summary = "List all simulation tenants for the current user's main tenant", tags = { TenantBase.TABNAME })
  @GetMapping(value = "/simulations", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<SimulationTenantInfo>> getSimulationTenants() {
    return new ResponseEntity<>(simulationTenantService.getSimulationTenants(), HttpStatus.OK);
  }

  @Operation(summary = "Latest replay of every simulation environment of the main tenant, for a comparison", description = """
      One row per environment that has been replayed at least once, with the metrics of its latest run and the figures
      derived from them: opening and end equity, gain, Calmar ratio and win rate. Returns are in percent already.
      Empty inside a simulation environment.""", tags = {
      TenantBase.TABNAME })
  @GetMapping(value = "/simulations/comparison", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<SimulationComparisonRow>> getSimulationComparison() {
    return ResponseEntity.ok(simulationComparisonService.getComparison());
  }

  @Operation(summary = "Start a historical replay of a simulation environment", description = "Replays the environment from the day after its immutable opening date to the requested end "
      + "date, using only the observations available on each of those days. The run executes in the background; "
      + "poll the run endpoint for its progress and its metrics.", tags = { TenantBase.TABNAME })
  @PostMapping(value = "/simulation/{idTenant}/run", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<AlgoSimulationResult> startSimulationRun(
      @Parameter(description = "ID of the simulation tenant", required = true) @PathVariable Integer idTenant,
      @Valid @RequestBody SimulationRunRequestDTO request) {
    return new ResponseEntity<>(replayService.submit(idTenant, request), HttpStatus.ACCEPTED);
  }

  @Operation(summary = "Status, progress and metrics of the historical replay of a simulation environment", tags = {
      TenantBase.TABNAME })
  @GetMapping(value = "/simulation/{idTenant}/run", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<AlgoSimulationResult> getSimulationRun(
      @Parameter(description = "ID of the simulation tenant", required = true) @PathVariable Integer idTenant) {
    return replayService.status(idTenant).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
  }

  @Operation(summary = "Strategy hierarchy and allocation weights the latest historical replay was based on", description = "Frozen when the run was submitted, so later edits of the shared hierarchy do not change it.", tags = {
      TenantBase.TABNAME })
  @GetMapping(value = "/simulation/{idTenant}/run/settings", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SimulationRunSettingsDto> getSimulationRunSettings(
      @Parameter(description = "ID of the simulation tenant", required = true) @PathVariable Integer idTenant) {
    return replayService.settings(idTenant).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
  }

  @Operation(summary = "Equity curve of the completed historical replay", description = """
      One point per fully valued day with the equity of the environment and the capital invested up to that day. Empty
      when the environment has never been replayed or its latest run did not complete.""", tags = {
      TenantBase.TABNAME })
  @GetMapping(value = "/simulation/{idTenant}/run/equity", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<SimulationRunEquityPoint>> getSimulationRunEquity(
      @Parameter(description = "ID of the simulation tenant", required = true) @PathVariable Integer idTenant) {
    return ResponseEntity.ok(replayService.equitySeries(idTenant));
  }

  @Operation(summary = "Comparison of the completed historical replay with a benchmark", description = """
      Calculated on request from the stored equity curve: the linked returns of the replay and the benchmark over the
      same days, the relative risk, the shadow portfolio and a chart. Without idBenchmark the stored benchmark of the
      environment is used, otherwise that of its main client; 0 compares none. No content when the replay has no
      completed curve or no benchmark resolves.""", tags = { TenantBase.TABNAME })
  @GetMapping(value = "/simulation/{idTenant}/run/benchmark", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<ReplayBenchmarkComparison> getSimulationRunBenchmark(
      @Parameter(description = "ID of the simulation tenant", required = true) @PathVariable Integer idTenant,
      @Parameter(description = "Benchmark for this request only; 0 for none") @RequestParam(required = false) Integer idBenchmark) {
    return replayBenchmarkService.compare(idTenant, idBenchmark).map(ResponseEntity::ok)
        .orElseGet(() -> ResponseEntity.noContent().build());
  }

  @Operation(summary = "Audit trail of the historical replay, newest day first", tags = { TenantBase.TABNAME })
  @GetMapping(value = "/simulation/{idTenant}/run/events", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Page<AlgoEventLog>> getSimulationRunEvents(
      @Parameter(description = "ID of the simulation tenant", required = true) @PathVariable Integer idTenant,
      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
    return ResponseEntity.ok(replayService.events(idTenant, page, Math.min(Math.max(size, 1), 200)));
  }

  @Operation(summary = "Window of the audit trail of the historical replay around an anchor day, newest day first", description = """
      Returns a bounded number of entries before the anchor day and as many from it on, together with the total number
      of entries of the run. A trail that fits into one window is returned whole, whatever the anchor day. Without an
      anchor day the end date of the run is used.""", tags = {
      TenantBase.TABNAME })
  @GetMapping(value = "/simulation/{idTenant}/run/events/window", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SimulationRunEventWindow> getSimulationRunEventWindow(
      @Parameter(description = "ID of the simulation tenant", required = true) @PathVariable Integer idTenant,
      @Parameter(description = "Day the window is centred on, defaults to the end date of the run") @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate anchorDate) {
    return ResponseEntity.ok(replayService.eventWindow(idTenant, anchorDate));
  }

  @Operation(summary = "Ask the running historical replay to stop after the day it is evaluating", tags = {
      TenantBase.TABNAME })
  @PostMapping(value = "/simulation/{idTenant}/run/cancel")
  public ResponseEntity<Void> cancelSimulationRun(
      @Parameter(description = "ID of the simulation tenant", required = true) @PathVariable Integer idTenant) {
    replayService.cancel(idTenant);
    return new ResponseEntity<>(HttpStatus.NO_CONTENT);
  }

  @Operation(summary = "Delete a simulation tenant and all its data", tags = { TenantBase.TABNAME })
  @DeleteMapping(value = "/simulation/{idTenant}")
  public ResponseEntity<Void> deleteSimulationTenant(
      @Parameter(description = "ID of the simulation tenant", required = true) @PathVariable Integer idTenant) {
    simulationTenantService.deleteSimulationTenant(idTenant);
    return new ResponseEntity<>(HttpStatus.NO_CONTENT);
  }

  @Operation(summary = "Persist the tax export dialog settings for the current tenant", tags = { TenantBase.TABNAME })
  @PatchMapping(value = "/taxexportsettings", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Void> saveTaxExportSettings(@RequestBody TaxStatementExportRequest taxExportSettings) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Tenant tenant = tenantJpaRepository.getReferenceById(user.getIdTenant());
    tenant.setTaxExportSettings(taxExportSettings);
    tenantJpaRepository.save(tenant);
    return new ResponseEntity<>(HttpStatus.OK);
  }

  @Autowired
  private PerformanceReportSettingsService reportSettingsService;

  @GetMapping(value = "/reportsettings", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<PerformanceReportSettings> getReportSettings() {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return ResponseEntity.ok(reportSettingsService.get(user.getIdTenant()));
  }

  @PatchMapping(value = "/reportsettings", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Void> saveReportSettings(@Valid @RequestBody PerformanceReportSettings settings) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    reportSettingsService.save(user.getIdTenant(), settings);
    return ResponseEntity.ok().build();
  }

  @Autowired
  private ReportLogoService reportLogoService;

  @Operation(summary = "Returns the logo of the PDF report of the current tenant", description = """
      The image is returned with the content type of its magic bytes, PNG or JPEG; without a logo the answer is 204.""", tags = {
      TenantBase.TABNAME })
  @GetMapping(value = "/reportlogo")
  public ResponseEntity<byte[]> getReportLogo() {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    byte[] logo = reportLogoService.get(user.getIdTenant());
    return logo == null ? ResponseEntity.noContent().build()
        : ResponseEntity.ok().contentType(ReportLogoService.mediaType(logo)).body(logo);
  }

  @Operation(summary = "Stores the logo of the PDF report of the current tenant", description = """
      A PNG or JPEG of at most 200 KB and between 32 and 2000 pixels in each dimension; it replaces a previous logo.
      Read-only tenant access is refused by the tenant read-only filter.""", tags = { TenantBase.TABNAME })
  @PutMapping(value = "/reportlogo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<Void> saveReportLogo(@RequestParam("file") MultipartFile file) throws IOException {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    reportLogoService.save(user.getIdTenant(), file.getBytes());
    return ResponseEntity.ok().build();
  }

  @Operation(summary = "Removes the logo of the PDF report of the current tenant", tags = { TenantBase.TABNAME })
  @DeleteMapping(value = "/reportlogo")
  public ResponseEntity<Void> deleteReportLogo() {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    reportLogoService.delete(user.getIdTenant());
    return ResponseEntity.noContent().build();
  }

  @Override
  protected TenantBaseCustom getTenantRepository() {
    return tenantJpaRepository;
  }

  @Override
  protected Integer createManagedClientTenant(String tenantName, User advisor) {
    Tenant advisorTenant = tenantJpaRepository.findById(advisor.getActualIdTenant())
        .orElseThrow(() -> new IllegalStateException("Advisor tenant not found"));
    Tenant tenant = new Tenant(tenantName, advisorTenant.getCurrency(), advisor.getIdUser(), TenantKindType.MAIN,
        false);
    return tenantJpaRepository.save(tenant).getIdTenant();
  }

  @Override
  protected String getManagedTenantName(Integer idTenant) {
    return tenantJpaRepository.findById(idTenant).map(Tenant::getTenantName).orElse(null);
  }

}
