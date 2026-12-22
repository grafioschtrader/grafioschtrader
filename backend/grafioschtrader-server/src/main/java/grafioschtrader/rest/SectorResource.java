package grafioschtrader.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.entities.User;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.dto.sector.SectorAdminDto.CompanyIssueDto;
import grafioschtrader.dto.sector.SectorAdminDto.CompanyKeyRequest;
import grafioschtrader.dto.sector.SectorAdminDto.ConflictDto;
import grafioschtrader.dto.sector.SectorAdminDto.IssueSectorRequest;
import grafioschtrader.dto.sector.SectorAdminDto.MappingDto;
import grafioschtrader.dto.sector.SectorAdminDto.MappingOverviewDto;
import grafioschtrader.dto.sector.SectorAdminDto.MarketClassOverviewDto;
import grafioschtrader.dto.sector.SectorAdminDto.ReplicationCandidateDto;
import grafioschtrader.dto.sector.SectorPanelDto;
import grafioschtrader.dto.sector.SectorPanelRequest.BondIssuerChoice;
import grafioschtrader.dto.sector.SectorPanelRequest.CommodityDistribution;
import grafioschtrader.dto.sector.SectorPanelRequest.Distribution;
import grafioschtrader.dto.sector.SectorPanelRequest.EquitySector;
import grafioschtrader.dto.sector.SectorPanelRequest.IssuerReference;
import grafioschtrader.dto.sector.SectorPanelRequest.Proxy;
import grafioschtrader.dto.sector.SectorPanelRequest.ProxyCandidate;
import grafioschtrader.dto.sector.SectorPanelRequest.ReplicationDecision;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.sector.CompanyKeyService;
import grafioschtrader.sector.SectorAdminService;
import grafioschtrader.sector.SectorConfigService;
import grafioschtrader.sector.SectorManualService;
import grafioschtrader.sector.SectorPanelService;
import grafioschtrader.types.MarketClass;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import tools.jackson.databind.JsonNode;

/**
 * Sector panel of a security and the administration views of the sector classification. Every endpoint answers 404
 * while the sector feature is switched off. Reads pass through the visibility rule of the sector classification; every
 * write is checked again by the service, which also decides whether the caller is an administrator or the owning tenant
 * of a private security.
 */
@RestController
@RequestMapping(RequestGTMappings.SECTOR_MAP)
@Tag(name = RequestGTMappings.SECTOR, description = """
    Sector classification of securities: the published profile with its decisions and last attempts, manual
    distributions and holdings files, and for administrators provider mappings, classification conflicts and the
    confirmation of replication methods.""")
public class SectorResource {

  private final FeatureConfig features;
  private final SectorPanelService panels;
  private final SectorConfigService configuration;
  private final SectorManualService manual;
  private final SectorAdminService admin;
  private final CompanyKeyService companies;
  private final TenantJpaRepository tenants;

  public SectorResource(FeatureConfig features, SectorPanelService panels, SectorConfigService configuration,
      SectorManualService manual, SectorAdminService admin, CompanyKeyService companies, TenantJpaRepository tenants) {
    this.companies = companies;
    this.features = features;
    this.panels = panels;
    this.configuration = configuration;
    this.manual = manual;
    this.admin = admin;
    this.tenants = tenants;
  }

  @Operation(summary = "Sector panel of a security", description = """
      Published profile, decisions, sector weights, the largest constituents and the last attempt per source and
      dataset, together with the actions the caller may perform. Answers 404 for a security the active tenant cannot
      read, for currencies, margin instruments and non-investable indices.""", tags = { RequestGTMappings.SECTOR })
  @GetMapping(value = "/{idSecuritycurrency}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorPanelDto> getPanel(@PathVariable Integer idSecuritycurrency) {
    return panel(idSecuritycurrency);
  }

  @Operation(summary = "Securities that may serve as proxy", description = """
      Readable securities with a replication confirmed as physical, leverage factor 1 and no pending confirmation
      whose name or ISIN contains the optional query; at most 500.""", tags = { RequestGTMappings.SECTOR })
  @GetMapping(value = "/{idSecuritycurrency}/proxycandidates", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<ProxyCandidate>> getProxyCandidates(@PathVariable Integer idSecuritycurrency,
      @RequestParam(required = false) String query) {
    return features.isSector() ? ResponseEntity.ok(panels.proxyCandidates(idSecuritycurrency, query))
        : ResponseEntity.notFound().build();
  }

  @Operation(summary = "List existing issuers for a direct bond", tags = { RequestGTMappings.SECTOR })
  @GetMapping(value = "/{idSecuritycurrency}/bondissuers", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<ValueKeyHtmlSelectOptions>> getBondIssuers(@PathVariable Integer idSecuritycurrency) {
    return features.isSector() ? ResponseEntity.ok(panels.bondIssuerCandidates(idSecuritycurrency))
        : ResponseEntity.notFound().build();
  }

  @Operation(summary = "Choose or withdraw the issuer of a direct bond without an automatic CUSIP assignment", tags = {
      RequestGTMappings.SECTOR })
  @PutMapping(value = "/{idSecuritycurrency}/bondissuer", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorPanelDto> setBondIssuer(@PathVariable Integer idSecuritycurrency,
      @RequestBody BondIssuerChoice request) {
    return write(idSecuritycurrency,
        () -> manual.setBondIssuer(idSecuritycurrency, request.idBondIssuer(), request.name()));
  }

  @Operation(summary = "Set or clear the issuer reference", description = """
      Administrator only, for a public security. The connector of the issuer builds the address from the reference;
      the change requests a refresh.""", tags = { RequestGTMappings.SECTOR })
  @PutMapping(value = "/{idSecuritycurrency}/issuerreference", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorPanelDto> setIssuerReference(@PathVariable Integer idSecuritycurrency,
      @RequestBody IssuerReference request) {
    return write(idSecuritycurrency,
        () -> configuration.setIssuerReference(idSecuritycurrency, request.issuerSource(), request.issuerRef()));
  }

  @Operation(summary = "Confirm the replication method", description = """
      Administrator only. A synthetic fund may name the provider whose aggregate is its economic exposure; otherwise
      it needs a proxy.""", tags = { RequestGTMappings.SECTOR })
  @PutMapping(value = "/{idSecuritycurrency}/replication", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorPanelDto> setReplication(@PathVariable Integer idSecuritycurrency,
      @RequestBody ReplicationDecision request) {
    return write(idSecuritycurrency,
        () -> configuration.setReplication(idSecuritycurrency, request.replication(), request.aggregateSource()));
  }

  @Operation(summary = "Choose or withdraw a proxy", description = """
      The administrator for a public security, the owning tenant for its private one. The target must be readable,
      confirmed physical and without leverage.""", tags = { RequestGTMappings.SECTOR })
  @PutMapping(value = "/{idSecuritycurrency}/proxy", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorPanelDto> setProxy(@PathVariable Integer idSecuritycurrency, @RequestBody Proxy request) {
    return write(idSecuritycurrency,
        () -> configuration.setProxy(idSecuritycurrency, request.idProxySecuritycurrency()));
  }

  @Operation(summary = "Refresh the sector profile now", description = """
      Administrator only, for a public security without a manual profile. The last publication stays visible while
      the request is pending.""", tags = { RequestGTMappings.SECTOR })
  @PostMapping(value = "/{idSecuritycurrency}/refresh", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorPanelDto> refreshNow(@PathVariable Integer idSecuritycurrency) {
    return write(idSecuritycurrency, () -> configuration.refreshNow(idSecuritycurrency));
  }

  @Operation(summary = "Save a manual sector distribution", description = """
      The administrator for a public fund or direct bond, the owning tenant for its private security. The weights are
      signed fractions that add up to one; the reason is required.""", tags = { RequestGTMappings.SECTOR })
  @PutMapping(value = "/{idSecuritycurrency}/distribution", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorPanelDto> saveDistribution(@PathVariable Integer idSecuritycurrency,
      @RequestBody Distribution request) {
    return write(idSecuritycurrency,
        () -> manual.saveDistribution(idSecuritycurrency, request.entries(), request.weights(), request.reason()));
  }

  @Operation(summary = "Save a manual commodity distribution", description = """
      The administrator for a public commodity security, the owning tenant for its private one. The weights are signed
      fractions per commodity group and type that add up to one and contain at least one economic group; the reason is
      required.""", tags = { RequestGTMappings.SECTOR })
  @PutMapping(value = "/{idSecuritycurrency}/commoditydistribution", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorPanelDto> saveCommodityDistribution(@PathVariable Integer idSecuritycurrency,
      @RequestBody CommodityDistribution request) {
    return write(idSecuritycurrency,
        () -> manual.saveCommodityDistribution(idSecuritycurrency, request.entries(), request.reason()));
  }

  @Operation(summary = "Import a holdings file", description = """
      Replaces the composition of a fund with the rows of a UTF-8 file in the prescribed semicolon format. An error
      names its line and keeps the previous composition.""", tags = { RequestGTMappings.SECTOR })
  @PostMapping(value = "/{idSecuritycurrency}/holdingsfile", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorPanelDto> importHoldings(@PathVariable Integer idSecuritycurrency,
      @RequestParam("file") MultipartFile file, @RequestParam String reason) throws Exception {
    byte[] content = file.getBytes();
    return write(idSecuritycurrency, () -> manual.importHoldings(idSecuritycurrency, content, reason));
  }

  @Operation(summary = "Remove the manual distribution or the imported file", description = """
      Withdraws the manual profile; the security shows UNCLASSIFIED until the refresh it starts has published a new
      composition.""", tags = { RequestGTMappings.SECTOR })
  @DeleteMapping(value = "/{idSecuritycurrency}/manualprofile", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorPanelDto> removeManualProfile(@PathVariable Integer idSecuritycurrency) {
    return write(idSecuritycurrency, () -> manual.removeManualProfile(idSecuritycurrency));
  }

  @Operation(summary = "Confirm the manual profile after an identity change", description = """
      Keeps the existing manual distribution or holdings file of a security whose identity changed.""", tags = {
      RequestGTMappings.SECTOR })
  @PostMapping(value = "/{idSecuritycurrency}/confirm", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorPanelDto> confirmManualProfile(@PathVariable Integer idSecuritycurrency) {
    return write(idSecuritycurrency, () -> manual.confirmManualProfile(idSecuritycurrency));
  }

  @Operation(summary = "Set the sector of a public direct equity", description = """
      Administrator only. The sector belongs to the equity issue and applies to every listing and every fund that
      holds it; null returns to the selection from the sources.""", tags = { RequestGTMappings.SECTOR })
  @PutMapping(value = "/{idSecuritycurrency}/equitysector", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SectorPanelDto> saveEquitySector(@PathVariable Integer idSecuritycurrency,
      @RequestBody EquitySector request) {
    return write(idSecuritycurrency,
        () -> manual.saveEquitySector(idSecuritycurrency, request.sector(), request.reason()));
  }

  @Operation(summary = "Market classes of issuer countries", tags = { RequestGTMappings.SECTOR })
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping(value = "/admin/marketclass", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<MarketClassOverviewDto> getMarketClasses() {
    return features.isSector() ? ResponseEntity.ok(admin.marketClassOverview()) : ResponseEntity.notFound().build();
  }

  @Operation(summary = "Assign a market class", description = "Supply marketClass by name or explicitly set it to null to clear it.", tags = {
      RequestGTMappings.SECTOR })
  @PreAuthorize("hasRole('ADMIN')")
  @PutMapping("/admin/marketclass/{countryCode}")
  public ResponseEntity<Void> saveMarketClass(@PathVariable String countryCode, @RequestBody JsonNode request) {
    if (!features.isSector()) {
      return ResponseEntity.notFound().build();
    }
    var value = request.get("marketClass");
    if (value == null) {
      return ResponseEntity.badRequest().build();
    }
    MarketClass marketClass;
    try {
      marketClass = value.isNull() ? null : MarketClass.valueOf(value.asString(""));
    } catch (IllegalArgumentException _) {
      return ResponseEntity.badRequest().build();
    }
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    admin.saveMarketClass(countryCode, marketClass, user.getId());
    return ResponseEntity.noContent().build();
  }

  @Operation(summary = "Provider mappings and unmapped keys", description = """
      Administrator only. Every mapping and every key still without one, from the last attempts of public funds and
      the observations of equity issues, with affected funds and summed weight.""", tags = { RequestGTMappings.SECTOR })
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping(value = "/admin/mapping", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<MappingOverviewDto> getMappings() {
    return features.isSector() ? ResponseEntity.ok(admin.mappingOverview()) : ResponseEntity.notFound().build();
  }

  @Operation(summary = "Save a provider mapping", description = """
      Administrator only. A sector key re-maps the observations at once; an asset class or exchange key queues a
      refresh of the funds whose last attempt listed it.""", tags = { RequestGTMappings.SECTOR })
  @PreAuthorize("hasRole('ADMIN')")
  @PutMapping(value = "/admin/mapping", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<MappingDto> saveMapping(@RequestBody MappingDto mapping) {
    return features.isSector() ? ResponseEntity.ok(admin.saveMapping(mapping)) : ResponseEntity.notFound().build();
  }

  @Operation(summary = "Classification conflicts", description = """
      Administrator only. Equity issues whose sources disagree, whose merge is blocked or which have blocked
      listings, with all observations.""", tags = { RequestGTMappings.SECTOR })
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping(value = "/admin/conflict", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<ConflictDto>> getConflicts() {
    return features.isSector() ? ResponseEntity.ok(admin.conflicts()) : ResponseEntity.notFound().build();
  }

  @Operation(summary = "Confirm or set the sector of an equity issue", description = """
      Administrator only. Sets the canonical sector with a reason, or returns to the selection from the sources when
      the sector is null. Funds, listings and proxies holding the issue are recalculated at once.""", tags = {
      RequestGTMappings.SECTOR })
  @PreAuthorize("hasRole('ADMIN')")
  @PutMapping(value = "/admin/issue/{idEquityIssue}/sector", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<ConflictDto>> saveIssueSector(@PathVariable Integer idEquityIssue,
      @RequestBody IssueSectorRequest request) {
    if (!features.isSector()) {
      return ResponseEntity.notFound().build();
    }
    manual.saveIssueSector(idEquityIssue, request.sector(), request.reason());
    return ResponseEntity.ok(admin.conflicts());
  }

  @Operation(summary = "Group, split or release the company of an equity issue", description = """
      Administrator only. A key groups the issue with every issue of the same key, split keeps it apart from a
      proposed group, and neither withdraws the decision so that the CUSIP issuer number of a US or Canadian ISIN is
      proposed again. A reason is required for a key or a split.""", tags = { RequestGTMappings.SECTOR })
  @PreAuthorize("hasRole('ADMIN')")
  @PutMapping(value = "/admin/issue/{idEquityIssue}/companykey", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<ConflictDto>> saveCompanyKey(@PathVariable Integer idEquityIssue,
      @RequestBody CompanyKeyRequest request) {
    if (!features.isSector()) {
      return ResponseEntity.notFound().build();
    }
    companies.saveCompanyKey(idEquityIssue, request.companyKey(), request.split(), request.reason());
    return ResponseEntity.ok(admin.conflicts());
  }

  @Operation(summary = "Group, split or release the company of a bond issuer", tags = { RequestGTMappings.SECTOR })
  @PreAuthorize("hasRole('ADMIN')")
  @PutMapping(value = "/admin/bondissuer/{idBondIssuer}/companykey")
  public ResponseEntity<Void> saveBondCompanyKey(@PathVariable Integer idBondIssuer,
      @RequestBody CompanyKeyRequest request) {
    if (!features.isSector()) {
      return ResponseEntity.notFound().build();
    }
    companies.saveBondCompanyKey(idBondIssuer, request.companyKey(), request.split(), request.reason());
    return ResponseEntity.noContent().build();
  }

  @Operation(summary = "Retry a blocked merge of two equity issues", description = """
      Administrator only. Retries the merge after a conflicting manual sector or company key was withdrawn. The funds,
      listings and proxies holding the merged issue are recalculated at once.""", tags = { RequestGTMappings.SECTOR })
  @PreAuthorize("hasRole('ADMIN')")
  @PostMapping(value = "/admin/issue/{idEquityIssue}/retrymerge", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<ConflictDto>> retryMerge(@PathVariable Integer idEquityIssue) {
    if (!features.isSector()) {
      return ResponseEntity.notFound().build();
    }
    companies.retryMerge(idEquityIssue);
    return ResponseEntity.ok(admin.conflicts());
  }

  @Operation(summary = "Search equity issues and bond issuers with their company grouping", description = """
      Administrator only. Search by ISIN, issuer key, company key or name, including the other share classes and
      issuers of each company found.""", tags = { RequestGTMappings.SECTOR })
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping(value = "/admin/company", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<CompanyIssueDto>> searchCompanyIssues(@RequestParam String query) {
    return features.isSector() ? ResponseEntity.ok(companies.searchIssues(query)) : ResponseEntity.notFound().build();
  }

  @Operation(summary = "Funds awaiting a replication decision", description = """
      Administrator only. Public funds with published holdings and unknown replication, largest value held over all
      tenants first, valued in the currency of the administrator's tenant.""", tags = { RequestGTMappings.SECTOR })
  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping(value = "/admin/replication", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<ReplicationCandidateDto>> getReplicationCandidates() {
    if (!features.isSector()) {
      return ResponseEntity.notFound().build();
    }
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    String currency = tenants.findById(user.getIdTenant()).orElseThrow().getCurrency();
    return ResponseEntity.ok(admin.replicationCandidates(currency));
  }

  private ResponseEntity<SectorPanelDto> write(Integer idSecuritycurrency, Runnable action) {
    if (!features.isSector()) {
      return ResponseEntity.notFound().build();
    }
    action.run();
    return panel(idSecuritycurrency);
  }

  private ResponseEntity<SectorPanelDto> panel(Integer idSecuritycurrency) {
    SectorPanelDto panel = features.isSector() ? panels.load(idSecuritycurrency) : null;
    return panel == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(panel);
  }
}
