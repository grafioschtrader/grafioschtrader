package grafioschtrader.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Statistics for bulk template upload operation results, categorizing each file by processing outcome")
public class SuccessFailedImportTransactionTemplate {
  @Schema(description = "Number of new templates successfully created from uploaded files")
  public int successNew;

  @Schema(description = "Number of existing templates successfully updated with new content")
  public int successUpdated;

  @Schema(description = "Number of data change requests saved for new templates in a template group of another user")
  public int proposedNew;

  @Schema(description = "Number of data change requests saved for existing templates in a template group of another user")
  public int proposedUpdated;

  @Schema(description = """
      Number of files that change nothing, because the template already has this content or the user already submitted the
      same data change request""")
  public int unchanged;

  @Schema(description = "Number of files with invalid filename format or metadata")
  public int fileNameError;

  @Schema(description = """
      Number of files with invalid template content, for example without a purpose or with a text that is too long""")
  public int contentError;
}
