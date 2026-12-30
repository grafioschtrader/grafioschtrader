package grafioschtrader.entities;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;
import org.springframework.util.Assert;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;

import grafiosch.BaseConstants;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.entities.Auditable;
import grafioschtrader.platformimport.TemplateConfiguration;
import grafioschtrader.types.TemplateCategory;
import grafioschtrader.types.TemplateFormatType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

// @JsonFilter("NON_TEMPLATE")
@Schema(description = """
    As each trading platform implements its own document design, one or more import templates
    must be created in GT according to these documents. It contains the pdf or csv template as text,
    which will be used for import transactions.""")
@Entity
@Table(name = ImportTransactionTemplate.TABNAME)
public class ImportTransactionTemplate extends Auditable {

  public static final String TABNAME = "imp_trans_template";

  /** Length of the database column template_purpose. */
  public static final int MAX_LENGTH_PURPOSE = 50;

  /** Length of the database column template_as_txt. */
  public static final int MAX_LENGTH_TEMPLATE = 4096;

  /** Configuration key of the line in the text that names the purpose. */
  public static final String CONF_TEMPLATE_PURPOSE = "templatePurpose";

  private static final String TEMPLATE_PURPOSE = CONF_TEMPLATE_PURPOSE + "=";
  private static final long serialVersionUID = 1L;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Basic(optional = false)
  @Column(name = "id_trans_imp_template")
  private Integer idTransactionImportTemplate;

  @Column(name = "id_trans_imp_platform")
  private Integer idTransactionImportPlatform;

  @Schema(description = "The purpose of the template.")
  @Column(name = "template_purpose")
  @PropertyAlwaysUpdatable
  private String templatePurpose;

  @Schema(description = "The category is also used for importing templates.")
  @Column(name = "template_category")
  @PropertyAlwaysUpdatable
  private byte templateCategory;

  @Schema(description = "Document type which are supported by the import of transactions.")
  @Column(name = "template_format_type")
  @PropertyAlwaysUpdatable
  private byte templateFormatType;

  @Schema(description = """
      The template is valid from this date, but this is only used if a transaction import matches several templates.
      In this case, the template with the most recent date compared to the date in the transaction import is used.""")
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "valid_since")
  @PropertyAlwaysUpdatable
  private LocalDate validSince;

  @Schema(description = """
      The same import template is differentiated by language. Has an informative character for the user
      and is used for differentiation when importing and exporting import templates.""")
  @Column(name = "template_language")
  @PropertyAlwaysUpdatable
  private String templateLanguage;

  @Schema(description = "Contains the import template as text.")
  @Column(name = "template_as_txt")
  @PropertyAlwaysUpdatable
  private String templateAsTxt;

  public ImportTransactionTemplate() {
  }

  public ImportTransactionTemplate(TemplateCategory templateCategory, TemplateFormatType templateFormatType,
      String templateLanguage) {
    this.templateCategory = templateCategory.getValue();
    this.templateFormatType = templateFormatType.getValue();
    this.templateLanguage = templateLanguage;
  }

  public Integer getIdTransactionImportTemplate() {
    return idTransactionImportTemplate;
  }

  public void setIdTransactionImportTemplate(Integer idTransactionImportTemplate) {
    this.idTransactionImportTemplate = idTransactionImportTemplate;
  }

  public Integer getIdTransactionImportPlatform() {
    return idTransactionImportPlatform;
  }

  public void setIdTransactionImportPlatform(Integer idTransactionImportPlatform) {
    this.idTransactionImportPlatform = idTransactionImportPlatform;
  }

  public TemplateFormatType getTemplateFormatType() {
    return TemplateFormatType.getTemplateFormatTypeByValue(templateFormatType);
  }

  public void setTemplateFormatType(TemplateFormatType templateFormatType) {
    this.templateFormatType = templateFormatType.getValue();
  }

  public String getTemplatePurpose() {
    return templatePurpose;
  }

  public void setTemplatePurpose(String templatePurpose) {
    this.templatePurpose = templatePurpose;
  }

  public TemplateCategory getTemplateCategory() {
    return TemplateCategory.getTemplateCategory(templateCategory);
  }

  public void setTemplateCategory(TemplateCategory templateCategory) {
    Assert.notNull(templateCategory, "Template category mustn't be null!");
    this.templateCategory = templateCategory.getValue();
  }

  public String getTemplateAsTxt() {
    return templateAsTxt;
  }

  public void setTemplateAsTxt(String templateAsTxt) {
    this.templateAsTxt = templateAsTxt;
  }

  public LocalDate getValidSince() {
    return validSince;
  }

  public void setValidSince(LocalDate validSince) {
    this.validSince = validSince;
  }

  public String getTemplateLanguage() {
    return templateLanguage;
  }

  public void setTemplateLanguage(String templateLanguage) {
    this.templateLanguage = templateLanguage;
  }

  @Override
  public Integer getId() {
    return idTransactionImportTemplate;
  }

  @JsonIgnore
  public boolean isLanguageLocaleOK() {
    return Arrays.stream(Locale.getAvailableLocales()).anyMatch(loc -> loc.getLanguage().equals(templateLanguage));
  }

  public boolean copyPurposeInTextToFieldPurpose() {
    if (templateAsTxt != null) {
      Pattern purposeP = Pattern.compile("^" + TEMPLATE_PURPOSE + "(.*)$", Pattern.MULTILINE);
      Matcher m = purposeP.matcher(templateAsTxt);
      if (m.find()) {
        templatePurpose = m.group(1);
        return true;
      }
    }
    return false;

  }

  /**
   * Checks whether the purpose and the template text fit into their database columns. The edit dialog limits its input
   * fields, but a template file can contain texts of any length.
   *
   * @return true if both texts are present and can be stored without being too long
   */
  public boolean hasStorableTextLengths() {
    return templatePurpose != null && templatePurpose.length() <= MAX_LENGTH_PURPOSE && templateAsTxt != null
        && templateAsTxt.length() <= MAX_LENGTH_TEMPLATE;
  }

  /**
   * Tells whether another template has the same purpose and text. The text of an exported template differs from the
   * stored one without a change by the user: the export moves the line with the purpose and uses the line breaks of the
   * server, and the dialog removes white space around the text. These differences are ignored.
   *
   * @param other the template to compare with
   * @return true if replacing one template with the other would change nothing
   */
  public boolean hasSameContent(ImportTransactionTemplate other) {
    return StringUtils.trimToEmpty(templatePurpose).equals(StringUtils.trimToEmpty(other.templatePurpose))
        && comparableText().equals(other.comparableText());
  }

  /**
   * Tells whether another template has the same category, document type, language and date. Together with the group
   * they form the key of a template.
   */
  public boolean hasSameKey(ImportTransactionTemplate other) {
    return templateCategory == other.templateCategory && templateFormatType == other.templateFormatType
        && Objects.equals(templateLanguage, other.templateLanguage) && Objects.equals(validSince, other.validSince);
  }

  private String comparableText() {
    return StringUtils.defaultString(templateAsTxt).replaceAll("\\r\\n?", "\n")
        .replaceAll("(?m)^" + TEMPLATE_PURPOSE + ".*(?:\\n|\\z)", "").trim();
  }

  public void replacePurposeInTemplateAsText() {
    // remove existing purpose
    templateAsTxt = templateAsTxt.replaceFirst(TEMPLATE_PURPOSE + ".*(?:\\r?\\n)?", "");
    // add purpose
    templateAsTxt = templateAsTxt.replaceFirst(Pattern.quote(TemplateConfiguration.SECTION_END),
        Matcher.quoteReplacement(
            TemplateConfiguration.SECTION_END + System.lineSeparator() + TEMPLATE_PURPOSE + this.templatePurpose));
  }

  @Override
  public String toString() {
    return "ImportTransactionTemplate [idTransactionImportTemplate=" + idTransactionImportTemplate
        + ", idTransactionImportPlatform=" + idTransactionImportPlatform + ", templatePurpose=" + templatePurpose
        + ", templateFormatType=" + templateFormatType + ", validSince=" + validSince + ", templateLanguage="
        + templateLanguage + ", templateAsTxt=" + templateAsTxt + "]";
  }

}
