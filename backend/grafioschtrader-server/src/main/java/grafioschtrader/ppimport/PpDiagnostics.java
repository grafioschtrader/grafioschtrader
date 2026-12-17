package grafioschtrader.ppimport;

import java.util.List;
import java.util.Locale;

import org.springframework.context.MessageSource;

import grafioschtrader.dto.PpAnalysisResult.Finding;
import grafioschtrader.dto.PpAnalysisResult.Shortfall;
import grafioschtrader.types.PpFindingCode;

/**
 * Collects diagnostics for one request so the preview and the locked import use the same language, calendar format,
 * numeric separators and machine-readable categories.
 *
 * @param messages GT application messages
 * @param locale   authenticated user's locale
 * @param findings destination shared with the enclosing report
 */
record PpDiagnostics(MessageSource messages, Locale locale, List<Finding> findings) implements PpLedger.Diagnostic {
  /** {@inheritDoc} */
  @Override
  public void report(boolean error, String source, PpFindingCode key) {
    findings.add(new Finding(error, source, messages.getMessage("gt.ppimport." + key.key(), null, locale), key));
  }

  /**
   * Render the required and available capacity consistently for both passes.
   *
   * @param shortage number of additional rows and remaining capacity
   */
  void limit(Shortfall shortage) {
    report(true, shortage.entity() + " " + number(shortage.required()) + " / " + number(shortage.available()),
        PpFindingCode.LIMIT);
  }
}
