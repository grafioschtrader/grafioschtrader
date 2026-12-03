package grafioschtrader.service;

import java.time.LocalDate;
import java.util.*;

import com.ezylang.evalex.Expression;

import grafioschtrader.algo.strategy.model.exposure.*;
import grafioschtrader.dto.IDateCloseHighLow;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.evalex.*;
import grafioschtrader.types.IndicatorCellStatus;

/**
 * Pure evaluation of daily historical prices through the decision day, using exactly the shared alert indicator
 * functions. Weekly and monthly indicators condense the same rows, so the sample frequency only decides when.
 */
public final class ExposureSignalEvaluator {
  private ExposureSignalEvaluator() {
  }

  /** Detached price input; indicator code never sees a managed entity or a projection proxy. */
  public record Sample(Integer getIdSecuritycurrency, LocalDate getDate, double getClose, Double getHigh, Double getLow,
      Double open, Long volume) implements IDateCloseHighLow {
    public static Sample of(Historyquote quote) {
      return new Sample(quote.getIdSecuritycurrency(), quote.getDate(), quote.getClose(), quote.getHigh(),
          quote.getLow(), quote.getOpen(), quote.getVolume());
    }
  }

  public record Decision(ExposureRegime regime, String rationale, Map<String, Double> indicators) {
  }

  public static Decision decide(List<Sample> series, ExposureSignalConfig config, ExposureRegime previous) {
    Map<String, Double> values = new LinkedHashMap<>();
    try {
      String entry = ExposureSignalConfigValidator.expression(config.getEnterExpression());
      String exitText = ExposureSignalConfigValidator.expression(config.getExitExpression());
      var functions = new IndicatorFunctionSet(IndicatorSeries.history(series));
      for (String text : List.of(entry, exitText))
        for (var needed : AlertExpressionSupport.observations(text).entrySet())
          if (functions.observations(needed.getKey()) < needed.getValue())
            throw new IndicatorUnavailableException(IndicatorCellStatus.NO_HISTORY);
      for (String text : List.of(entry, exitText)) {
        for (String call : AlertExpressionSupport.indicatorCalls(text).keySet()) {
          double value = AlertExpressionSupport.create(call, functions).evaluate().getNumberValue().doubleValue();
          if (!Double.isFinite(value))
            throw new IndicatorUnavailableException(IndicatorCellStatus.INVALID_DATA);
          values.put(call, value);
        }
      }
      boolean enter = evaluate(entry, series, functions);
      boolean exit = evaluate(exitText, series, functions);
      return new Decision(enter == exit ? previous : enter ? ExposureRegime.INVESTED : ExposureRegime.REDUCED,
          enter && exit ? "EXPOSURE_SIGNAL_AMBIGUOUS" : null, Collections.unmodifiableMap(values));
    } catch (Exception e) {
      for (Throwable cause = e; cause != null; cause = cause.getCause()) {
        if (cause instanceof IndicatorUnavailableException unavailable
            && unavailable.getStatus() == IndicatorCellStatus.NO_HISTORY)
          return new Decision(previous, "EXPOSURE_HISTORY_SHORT", Map.of());
      }
      return new Decision(previous, "EXPOSURE_INVALID_DATA", Map.of());
    }
  }

  private static boolean evaluate(String text, List<Sample> series, IndicatorFunctionSet functions) throws Exception {
    Expression expression = AlertExpressionSupport.create(text, functions);
    Sample last = series.getLast();
    for (String variable : expression.getUsedVariables()) {
      Number value = switch (variable.toUpperCase(Locale.ROOT)) {
      case "PRICE" -> last.getClose();
      case "PREVCLOSE" -> series.get(series.size() - 2).getClose();
      case "OPEN" -> last.open();
      case "HIGH" -> last.getHigh();
      case "LOW" -> last.getLow();
      case "VOLUME" -> last.volume();
      default -> null;
      };
      if (value == null || !Double.isFinite(value.doubleValue()))
        throw new IndicatorUnavailableException(IndicatorCellStatus.INVALID_DATA);
      expression.with(variable, value);
    }
    return expression.evaluate().getBooleanValue();
  }
}
