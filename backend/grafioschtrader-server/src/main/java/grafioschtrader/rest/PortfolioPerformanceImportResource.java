package grafioschtrader.rest;

import java.io.IOException;

import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import grafiosch.entities.User;
import grafioschtrader.dto.PpAnalysisResult;
import grafioschtrader.ppimport.PpAnalysisService;
import grafioschtrader.ppimport.PpFileReader;
import grafioschtrader.ppimport.PpModelConverter;
import io.swagger.v3.oas.annotations.Operation;

/** Stateless upload. The file is decrypted and converted before opening the read transaction. */
@RestController
@RequestMapping(RequestGTMappings.PPIMPORT_MAP)
public class PortfolioPerformanceImportResource {
  private final PpAnalysisService analysis;

  public PortfolioPerformanceImportResource(PpAnalysisService analysis) {
    this.analysis = analysis;
  }

  @Operation(summary = "Analyze a Portfolio Performance file for the current tenant without saving it")
  @PostMapping(value = "/analyze", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public PpAnalysisResult analyze(@RequestPart("file") MultipartFile file,
      @RequestPart(value = "password", required = false) String password) throws IOException {
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    var document = new PpFileReader().read(file.getBytes(), password);
    return analysis.analyze(user, document.format(), PpModelConverter.convert(document.client()));
  }
}
