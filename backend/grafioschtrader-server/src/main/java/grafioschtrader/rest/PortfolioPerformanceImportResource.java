package grafioschtrader.rest;

import java.io.IOException;
import java.util.Arrays;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import grafiosch.entities.User;
import grafiosch.error.ErrorWrapper;
import grafiosch.error.SingleNativeMsgError;
import grafioschtrader.dto.PpAnalysisResult;
import grafioschtrader.dto.PpImportJobStatus;
import grafioschtrader.dto.PpImportMapping;
import grafioschtrader.dto.PpImportReport;
import grafioschtrader.ppimport.ImportContext;
import grafioschtrader.ppimport.ImportFileReader;
import grafioschtrader.ppimport.PpAnalysisService;
import grafioschtrader.ppimport.PpFileReader;
import grafioschtrader.ppimport.PpImportJobs;
import grafioschtrader.ppimport.PpImportService;
import grafioschtrader.ppimport.PpRequestBudget;
import grafioschtrader.service.GlobalparametersService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Accepts portfolio exports for analysis, rehearsal and final import. No upload or password is retained between calls.
 * Analysis and rehearsal share a per-user daily budget. The final write consumes the rehearsal's receipt.
 */
@Tag(name = "Portfolio Performance import")
@RestController
@RequestMapping(RequestGTMappings.PPIMPORT_MAP)
public class PortfolioPerformanceImportResource {
  private final PpAnalysisService analysis;

  private final PpImportService importer;

  private final PpRequestBudget budget;
  private final ImportFileReader reader;
  private final GlobalparametersService parameters;
  private final PpImportJobs jobs;
  private final MessageSource messages;
  private final long maxUpload;

  /**
   * @param analysis   read-only portfolio and listing inspection
   * @param importer   shared validation and transaction workflow
   * @param reader     content-based dispatch for supported exports
   * @param parameters currency catalogue for the request
   * @param budget     per-user allowance for analysis and dry runs
   * @param jobs       background checks and imports
   * @param messages   texts of rejected submissions
   * @param maxUpload  largest upload accepted for a background job, in bytes
   */
  public PortfolioPerformanceImportResource(PpAnalysisService analysis, PpImportService importer,
      PpRequestBudget budget, ImportFileReader reader, GlobalparametersService parameters, PpImportJobs jobs,
      MessageSource messages, @Value("${gt.ppimport.job.max.upload:52428800}") long maxUpload) {
    this.jobs = jobs;
    this.messages = messages;
    this.maxUpload = maxUpload;
    this.reader = reader;
    this.parameters = parameters;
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
  @Operation(summary = "Analyze a portfolio export for the current tenant without saving it")
  @PostMapping(value = "/analyze", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public PpAnalysisResult analyze(@RequestPart("file") MultipartFile file,
      @RequestPart(value = "mapping", required = false) PpImportMapping mapping,
      @RequestPart(value = "selections", required = false) Map<String, Integer> selections,
      @RequestPart(value = "password", required = false) String password) throws IOException {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    budget.reserve(user);
    var context = ImportContext.current(user, parameters);
    var document = reader.read(file.getBytes(), password, context);
    return analysis.analyze(user, document.format(), document.data(), selections == null ? Map.of() : selections, true,
        mapping, context.today());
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

  /**
   * Accept a check or an import for execution in the background and answer at once, so that a large file does not
   * outlast the read timeout of a reverse proxy. A repeated submission with the same request identifier returns the
   * existing job.
   *
   * @param file         original upload
   * @param password     optional decryption password, used only within this request
   * @param verification receipt of the successful check, required for an import
   * @param mapping      choices for the file
   * @param dryRun       "true" for a check, "false" for the import
   * @param requestId    identifier the client generated for this submission
   * @return HTTP 202 with the job status; 409 while the tenant has an open job; 429 when the queue is full
   * @throws IOException if the multipart content cannot be read
   */
  @Operation(summary = "Submit a check or import of a portfolio export as a background job")
  @PostMapping(value = "/jobs", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<PpImportJobStatus> submitJob(@RequestPart("file") MultipartFile file,
      @RequestPart(value = "password", required = false) String password,
      @RequestPart(value = "verification", required = false) String verification,
      @RequestPart("mapping") PpImportMapping mapping, @RequestPart("dryRun") String dryRun,
      @RequestPart("requestId") String requestId) throws IOException {
    User user = importer.writer();
    if (file.getSize() > maxUpload) {
      throw PpFileReader.invalid("job.oversize");
    }
    boolean check = Boolean.parseBoolean(dryRun.strip());
    byte[] content = file.getBytes();
    try {
      return ResponseEntity.status(HttpStatus.ACCEPTED).body(jobs.submit(PpImportJobs.Owner.of(user), requestId, check,
          content.length, () -> importer.admit(user, content, password, mapping, check, verification)));
    } finally {
      Arrays.fill(content, (byte) 0);
    }
  }

  /**
   * Poll a background check or import of the caller.
   *
   * @param id job identifier from the submission
   * @return the status, or HTTP 404 for an unknown, expired or foreign job
   */
  @Operation(summary = "Read the state, progress and report of an own background import job")
  @GetMapping(value = "/jobs/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<PpImportJobStatus> jobStatus(@PathVariable String id) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return ResponseEntity.of(jobs.status(id, PpImportJobs.Owner.of(user)));
  }

  /**
   * Answer a submission the queue cannot accept with its status and a text in the caller's language.
   *
   * @param ex rejection with status and message key
   * @return error body shown by the client's error toast
   */
  @ExceptionHandler(PpImportJobs.Rejected.class)
  public ResponseEntity<ErrorWrapper> rejected(PpImportJobs.Rejected ex) {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return ResponseEntity.status(ex.status).body(new ErrorWrapper(
        new SingleNativeMsgError(messages.getMessage(ex.messageKey, null, user.createAndGetJavaLocale()))));
  }
}
