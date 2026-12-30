package grafioschtrader.platformimport;

import java.util.List;

/**
 * One finding about an import template.
 *
 * @param code       what is wrong
 * @param line       line in the text of the template as it was passed, counted from 1; null when it concerns no line
 * @param field      the field definition or configuration key it is about
 * @param messageKey key of the message
 * @param arguments  arguments of the message
 */
public record TemplateFinding(TemplateFindingCode code, Integer line, String field, String messageKey,
    List<Object> arguments) {

  public static TemplateFinding of(TemplateFindingCode code, Integer line, String field, Object... arguments) {
    return withMessage(code, line, field, code.getMessageKey(), arguments);
  }

  static TemplateFinding withMessage(TemplateFindingCode code, Integer line, String field, String messageKey,
      Object... arguments) {
    return new TemplateFinding(code, line, field, messageKey, List.of(arguments));
  }

  public boolean isError() {
    return code.getSeverity() == TemplateFindingCode.Severity.ERROR;
  }
}
