package grafioschtrader.mcp;

import java.time.LocalDate;

import grafioschtrader.types.TemplateCategory;
import grafioschtrader.types.TemplateFormatType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * An import template as an assistant hands it over. The group, the id and the version are parameters of the tools and
 * deliberately no fields here. The descriptions are what a language model gets to see.
 */
@Schema(description = "Draft of a template that reads the documents of a trading platform")
public record ImportTemplateDraft(
    @Schema(description = "What the template is for, for example BUY_SELL_INSTRUMENT") TemplateCategory category,
    @Schema(description = "Kind of document the template reads") TemplateFormatType documentType,
    @Schema(description = "Language code of the document, for example de") String language, @Schema(description = """
        First day the layout of the document is in use, yyyy-MM-dd. It decides only when several templates match a \
        document""") LocalDate validSince, @Schema(description = """
        The template: for PDF the text of a document with its values replaced by fields, for CSV one line field=column \
        header per column; then the line [END] and the configuration with a line templatePurpose= of at most 50 \
        characters. At most 4096 characters""") String templateText) {
}
