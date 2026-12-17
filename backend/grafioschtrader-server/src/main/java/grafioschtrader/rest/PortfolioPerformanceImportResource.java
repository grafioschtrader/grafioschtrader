package grafioschtrader.rest;

import java.io.IOException;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import grafiosch.common.ClientClock;
import grafiosch.entities.User;
import grafioschtrader.dto.PpAnalysisResult;
import grafioschtrader.dto.PpImportMapping;
import grafioschtrader.dto.PpImportReport;
import grafioschtrader.ppimport.PpAnalysisService;
import grafioschtrader.ppimport.PpFileReader;
import grafioschtrader.ppimport.PpImportService;
import grafioschtrader.ppimport.PpModelConverter;
import grafioschtrader.ppimport.PpRequestBudget;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Accepts PP uploads for analysis, rehearsal and final import. No upload or password is retained between calls.
 * Analysis and rehearsal share a per-user daily budget. The final write consumes the rehearsal's receipt.
 */
@Tag(name = "Portfolio Performance import")
@RestController
@RequestMapping(RequestGTMappings.PPIMPORT_MAP)
public class PortfolioPerformanceImportResource {
  private final PpAnalysisService analysis;

  private final PpImportService importer;

  private final PpRequestBudget budget;

  /**
   * @param analysis read-only portfolio and listing inspection
   * @param importer shared validation and transaction workflow
   * @param budget   per-user allowance for analysis and dry runs
   */
  public PortfolioPerformanceImportResource(PpAnalysisService analysis, PpImportService importer,
      PpRequestBudget budget) {
    this.budget = budget;
    this.analysis = analysis;
    this.importer = importer;
  }

  /**
   * Analyse an upload or refresh the dependent options after a mapping edit.
   *
   * @param file       original binary PP upload
   * @param mapping    current group and account choices, null on initial upload
   * @param selections explicit listing keys by PP instrument, null for automatic matching
   * @param password   optional decryption password
   * @return proposals and localized findings for the authenticated tenant
   * @throws IOException                                          if the multipart content cannot be read
   * @throws grafiosch.exceptions.LimitEntityTransactionException if the shared request allowance is exhausted
   */
  @Operation(summary = "Analyze a Portfolio Performance file for the current tenant without saving it")
  @PostMapping(value = "/analyze", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public PpAnalysisResult analyze(@RequestPart("file") MultipartFile file,
      @RequestPart(value = "mapping", required = false) PpImportMapping mapping,
      @RequestPart(value = "selections", required = false) Map<String, Integer> selections,
      @RequestPart(value = "password", required = false) String password) throws IOException {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    budget.reserve(user);
    var document = new PpFileReader().read(file.getBytes(), password);
    return analysis.analyze(user, document.format(), PpModelConverter.convert(document.client()),
        selections == null ? Map.of() : selections, true, mapping, ClientClock.today());
  }

  /**
   * Rehearse all writes with the real repositories and roll back the portfolio transaction.
   *
   * @param file     original binary PP upload
   * @param password optional decryption password
   * @param mapping  choices for the submitted file
   * @return result including a one-use receipt on success
   * @throws IOException                                          if the multipart content cannot be read
   * @throws grafiosch.exceptions.LimitEntityTransactionException if the shared request allowance is exhausted
   */
  @Operation(summary = "Prepare shared currency pairs and roll back all portfolio and booking changes")
  @PostMapping(value = "/dryrun", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public PpImportReport dryRun(@RequestPart("file") MultipartFile file,
      @RequestPart(value = "password", required = false) String password,
      @RequestPart("mapping") PpImportMapping mapping) throws IOException {
    budget.reserve((User) SecurityContextHolder.getContext().getAuthentication().getDetails());
    return importer.execute(file.getBytes(), password, mapping, true, null);
  }

  /**
   * Revalidate and persist a successfully rehearsed import for the same user and tenant.
   *
   * @param file         byte-identical PP upload from the rehearsal
   * @param password     optional decryption password
   * @param verification receipt issued for the submitted file and mapping
   * @param mapping      choices from the successful rehearsal
   * @return report including identifiers only for committed entities
   * @throws IOException                                 if the multipart content cannot be read
   * @throws grafiosch.exceptions.DataViolationException if the receipt is invalid or expired
   */
  @Operation(summary = "Import the mapped portfolios and bookings atomically")
  @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public PpImportReport importFile(@RequestPart("file") MultipartFile file,
      @RequestPart(value = "password", required = false) String password,
      @RequestPart(value = "verification", required = false) String verification,
      @RequestPart("mapping") PpImportMapping mapping) throws IOException {
    return importer.execute(file.getBytes(), password, mapping, false, verification);
  }
}
