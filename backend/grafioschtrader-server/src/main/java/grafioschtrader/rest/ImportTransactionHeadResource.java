package grafioschtrader.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import grafiosch.entities.User;
import grafiosch.rest.UpdateCreateDeleteWithTenantJpaRepository;
import grafiosch.rest.UpdateCreateDeleteWithTenantResource;
import grafioschtrader.entities.ImportTransactionHead;
import grafioschtrader.repository.ImportTransactionHeadJpaRepository;
import grafioschtrader.repository.ImportTransactionHeadJpaRepositoryImpl.SuccessFailedDirectImportTransaction;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Rest service for head of import transactions.
 */
@RestController
@RequestMapping(RequestGTMappings.IMPORTTRANSACTIONHEAD_MAP)
@Tag(name = RequestGTMappings.IMPORTTRANSACTIONHEAD, description = "Controller for Import transaction head")
public class ImportTransactionHeadResource extends UpdateCreateDeleteWithTenantResource<ImportTransactionHead> {

  @Autowired
  private ImportTransactionHeadJpaRepository importTransactionHeadJpaRepository;

  public ImportTransactionHeadResource() {
    super(ImportTransactionHead.class);
  }

  @Operation(summary = "Return all import transaction head for a specified security account", description = "", tags = {
      RequestGTMappings.IMPORTTRANSACTIONHEAD })
  @GetMapping(value = "/securityaccount/{idSecuritycashaccount}", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<List<ImportTransactionHead>> getImportTransactionHeadBySecurityaccount(
      @PathVariable final Integer idSecuritycashaccount) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return new ResponseEntity<>(importTransactionHeadJpaRepository
        .findBySecurityaccount_idSecuritycashAccountAndIdTenant(idSecuritycashaccount, user.getIdTenant()),
        HttpStatus.OK);
  }

  @Operation(summary = "Upload one or more PDF files, each for a single transaction.", description = """
      With useGtPlatform set, the import templates are taken from the tenant's Grafioschtrader import platform instead
      of the securities account's trading platform mapping.""", tags = { RequestGTMappings.IMPORTTRANSACTIONHEAD })
  @PostMapping(value = "/{idSecuritycashaccount}/uploadpdftransactions", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<SuccessFailedDirectImportTransaction> uploadPdfTransactions(
      @PathVariable() Integer idSecuritycashaccount, @RequestParam("file") MultipartFile[] uploadFiles,
      @RequestParam(required = false, defaultValue = "false") boolean useGtPlatform) throws Exception {
    return new ResponseEntity<>(importTransactionHeadJpaRepository
        .uploadPdfFileSecurityAccountTransactions(idSecuritycashaccount, uploadFiles, useGtPlatform), HttpStatus.OK);
  }

  @Operation(summary = "Upload different kind of transaction files with a existing transaction head record.", description = "", tags = {
      RequestGTMappings.IMPORTTRANSACTIONHEAD })
  @PostMapping(value = "/{idTransactionHead}/uploadtransaction", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Void> uploadCsvFileSecurityAccountTransactions(@PathVariable() Integer idTransactionHead,
      @RequestParam("file") MultipartFile[] uploadFiles,
      @RequestParam(required = false) Integer idTransactionImportTemplate) throws Exception {
    importTransactionHeadJpaRepository.uploadCsvPdfTxtFileSecurityAccountTransactions(idTransactionHead, uploadFiles,
        idTransactionImportTemplate);
    return ResponseEntity.noContent().build();
  }

  @Operation(summary = "Delete the transactions created by an import, newest first, so the import can be run again.", description = """
      Refused when another transaction of the tenant is dated on or after the day of the earliest imported transaction,
      when an imported transaction lies within a closed period or is referenced by a simulation opening, a security
      action, a security transfer or a standing order. The import positions are kept. Returns the number of deleted
      transactions.""", tags = {
      RequestGTMappings.IMPORTTRANSACTIONHEAD })
  @PostMapping(value = "/{idTransactionHead}/rollback", produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<Integer> rollbackImportedTransactions(@PathVariable Integer idTransactionHead) {
    return ResponseEntity.ok(importTransactionHeadJpaRepository.rollbackImportedTransactions(idTransactionHead));
  }

  @Override
  protected UpdateCreateDeleteWithTenantJpaRepository<ImportTransactionHead> getUpdateCreateJpaRepository() {
    return importTransactionHeadJpaRepository;
  }

}
