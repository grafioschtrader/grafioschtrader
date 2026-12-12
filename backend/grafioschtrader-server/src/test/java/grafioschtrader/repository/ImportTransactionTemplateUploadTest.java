package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.multipart.MultipartFile;

import grafioschtrader.dto.SuccessFailedImportTransactionTemplate;
import grafioschtrader.entities.ImportTransactionTemplate;

/**
 * Template files that do not fit into the database have to be counted as content errors, and the remaining files of the
 * same upload must still be processed. Before this check the first such file ended the upload with a database error.
 * Refused files never reach a repository, hence neither a Spring context nor a database is needed.
 */
class ImportTransactionTemplateUploadTest {

  private static final String FILE_NAME = "paid_dividend_interest-PDF-20180101-de.tmpl";

  @BeforeEach
  void login() {
    SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("user", "password"));
  }

  @AfterEach
  void logout() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void tooLongFilesAreContentErrorsAndDoNotEndTheUpload() throws Exception {
    String longPurpose = template("Bardividende Saxo Bank CH (Corporate Action Detail Report)", 200);
    String longText = template("Zins oder Dividende", 4097);
    SuccessFailedImportTransactionTemplate result = new ImportTransactionTemplateJpaRepositoryImpl()
        .uploadImportTemplateFiles(1, new MultipartFile[] { file(longPurpose), file(longText), file(longPurpose) });
    assertThat(result.contentError).isEqualTo(3);
    assertThat(result.successNew).isZero();
    assertThat(result.successUpdated).isZero();
    assertThat(result.fileNameError).isZero();
  }

  @ParameterizedTest
  @CsvSource({ "50,4096,true", "51,4096,false", "50,4097,false" })
  void textsMayFillTheirDatabaseColumns(int purposeLength, int templateLength, boolean storable) {
    ImportTransactionTemplate template = new ImportTransactionTemplate();
    template.setTemplateAsTxt(template("ä".repeat(purposeLength), templateLength));
    assertThat(template.copyPurposeInTextToFieldPurpose()).isTrue();
    assertThat(template.getTemplatePurpose()).hasSize(purposeLength);
    assertThat(template.hasStorableTextLengths()).isEqualTo(storable);
  }

  private static String template(String purpose, int length) {
    String end = "\r\n[END]\r\ntemplatePurpose=" + purpose + "\r\ndateFormat=dd-MMM-yyyy";
    return "x".repeat(length - end.length()) + end;
  }

  private static MultipartFile file(String text) {
    return new MockMultipartFile("file", FILE_NAME, "text/plain", text.getBytes(StandardCharsets.UTF_8));
  }
}
