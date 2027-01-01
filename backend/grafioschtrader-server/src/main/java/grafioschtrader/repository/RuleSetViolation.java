package grafioschtrader.repository;

import grafiosch.exceptions.DataViolationException;

/**
 * A reason why a trading calendar rule set cannot be saved.
 *
 * @param type        kind of the violation
 * @param field       property key of the field, as {@link DataViolationException} takes it
 * @param messageKey  key of the message
 * @param idOther     the rule set the violation is about when it is not the checked one, otherwise null
 * @param messageArgs arguments of the message
 */
public record RuleSetViolation(Type type, String field, String messageKey, Integer idOther, Object... messageArgs) {

  /** The kinds, which an AI assistant sees as the code of a finding. */
  public enum Type {
    YAML_INVALID, RULE_SET_EMPTY, PARENT_UNKNOWN, INHERITANCE_CYCLE, RANGE_EMPTY, MIC_USED, NAME_USED
  }

  public DataViolationException toException() {
    return new DataViolationException(field, messageKey, messageArgs);
  }
}
