package grafioschtrader.service;

import java.util.EnumSet;

import grafioschtrader.algo.strategy.model.exposure.*;
import grafioschtrader.evalex.AlertExpressionException;
import grafioschtrader.evalex.AlertExpressionSupport;
import grafioschtrader.evalex.IndicatorData;
import grafioschtrader.types.IndicatorResultType;

/**
 * Single executable contract used by strategy saves and replay readiness. Expression errors stay
 * {@link AlertExpressionException}s, so the caller can show them in the user's language.
 */
public final class ExposureSignalConfigValidator {
  private ExposureSignalConfigValidator() {
  }

  public static void executable(ExposureSignalConfig config) {
    if (config == null || config.getSignalBinding() == null || config.getSampleFrequency() == null)
      throw new IllegalArgumentException("Signal binding and sample frequency are required");
    if ((config.getSignalBinding() == ExposureSignalBinding.SIGNAL_REFERENCE) != (config
        .getIdReferenceSecurity() != null))
      throw new IllegalArgumentException("A reference security is required exactly for reference signals");
    Double invested = config.getInvestedPercentage(), reduced = config.getReducedPercentage();
    if (invested == null || reduced == null || !Double.isFinite(invested) || !Double.isFinite(reduced) || invested <= 0
        || invested > 100 || reduced < 0 || reduced >= invested)
      throw new IllegalArgumentException("Require 0 <= reduced percentage < invested percentage <= 100");
    for (String expression : new String[] { config.getEnterExpression(), config.getExitExpression() }) {
      if (expression == null || expression.length() > 500)
        throw new AlertExpressionException("ALERT_EXPRESSION_LENGTH");
      expression = expression(expression);
      // The replay keeps SIGNAL_WINDOW daily rows per instrument, whatever the decision frequency.
      AlertExpressionSupport.validate(expression, EnumSet.of(IndicatorData.SERIES), AlgoReplayMarketData.SIGNAL_WINDOW);
      if (AlertExpressionSupport.resultType(expression) != IndicatorResultType.BOOLEAN)
        throw new IllegalArgumentException("Entry and exit expressions must be boolean");
    }
  }

  /** EvalEx uses symbolic logical operators; the signal editor also accepts the documented word forms. */
  static String expression(String text) {
    return text.replaceAll("(?i)\\bAND\\b", "&&").replaceAll("(?i)\\bOR\\b", "||");
  }
}
