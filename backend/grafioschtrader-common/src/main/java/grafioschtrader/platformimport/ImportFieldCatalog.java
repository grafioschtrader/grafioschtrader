package grafioschtrader.platformimport;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import grafioschtrader.types.TemplateFormatType;

/**
 * The fields an import template may use. {@link ImportProperties} also has properties for internal use, therefore its
 * properties alone do not tell what a template may name.
 */
public final class ImportFieldCatalog {

  private static final Set<String> PDF_FIELDS = Collections.unmodifiableSet(new LinkedHashSet<>(
      List.of("datetime", "date", "time", "exdiv", "transType", "sn", "isin", "symbol", "units", "quotation", "ac",
          "cin", "cac", "cex", "tc1", "tc2", "tc3", "reduce", "tt1", "tt2", "cct", "ta", "sf1", "per")));

  private static final Set<String> CSV_FIELDS;

  static {
    Set<String> fields = new LinkedHashSet<>(PDF_FIELDS);
    fields.add(ImportProperties.ORDER);
    CSV_FIELDS = Collections.unmodifiableSet(fields);
  }

  private ImportFieldCatalog() {
  }

  /** The fields of a document type in the order in which they are shown. */
  public static Set<String> fields(TemplateFormatType formatType) {
    return formatType == TemplateFormatType.CSV ? CSV_FIELDS : PDF_FIELDS;
  }
}
