package grafioschtrader.service;

import static org.assertj.core.api.Assertions.*;

import java.time.LocalDate;
import java.util.*;

import org.junit.jupiter.api.Test;

import grafioschtrader.algo.strategy.model.exposure.*;
import grafioschtrader.evalex.AlertExpressionException;

class ExposureSignalEvaluatorTest {
  @Test
  void smaUsesCurrentSampleAndRequiresOneExtraObservation() {
    var config = config("PRICE > SMA(3)", "PRICE < SMA(3)");
    var rows = rows(100, 100, 100, 90, 120);
    assertThat(ExposureSignalEvaluator.decide(rows.subList(0, 3), config, ExposureRegime.UNKNOWN).rationale())
        .isEqualTo("EXPOSURE_HISTORY_SHORT");
    var reduced = ExposureSignalEvaluator.decide(rows.subList(0, 4), config, ExposureRegime.UNKNOWN);
    assertThat(reduced.regime()).isEqualTo(ExposureRegime.REDUCED);
    assertThat(reduced.indicators().get("SMA(3)")).isCloseTo(96.6666666667, within(1e-8));
    var invested = ExposureSignalEvaluator.decide(rows, config, reduced.regime());
    assertThat(invested.regime()).isEqualTo(ExposureRegime.INVESTED);
    assertThat(invested.indicators().get("SMA(3)")).isCloseTo(103.3333333333, within(1e-8));
  }

  @Test
  void equalityAmbiguityAndHysteresisPreserveState() {
    for (var previous : List.of(ExposureRegime.UNKNOWN, ExposureRegime.INVESTED)) {
      assertThat(ExposureSignalEvaluator
          .decide(rows(100, 100, 100, 100), config("PRICE > SMA(3)", "PRICE < SMA(3)"), previous).regime())
              .isEqualTo(previous);
      var ambiguous = ExposureSignalEvaluator.decide(rows(100, 100), config("PRICE > 90", "PRICE < 110"), previous);
      assertThat(ambiguous.regime()).isEqualTo(previous);
      assertThat(ambiguous.rationale()).isEqualTo("EXPOSURE_SIGNAL_AMBIGUOUS");
      assertThat(ExposureSignalEvaluator
          .decide(rows(100, 100, 100, 101), config("PRICE > SMA(3) * 1.02", "PRICE < SMA(3) * 0.98"), previous)
          .regime()).isEqualTo(previous);
    }
  }

  @Test
  void unavailableVariablesAndIndicatorsInShortCircuitedBranchesDoNotInventSignals() {
    assertThat(ExposureSignalEvaluator
        .decide(rows(100, 110), config("HIGH > PRICE", "PRICE < 0"), ExposureRegime.UNKNOWN).rationale())
            .isEqualTo("EXPOSURE_INVALID_DATA");
    assertThat(ExposureSignalEvaluator
        .decide(rows(100, 110), config("PRICE > 0 OR SMA(200) > PRICE", "PRICE < 0"), ExposureRegime.UNKNOWN)
        .rationale()).isEqualTo("EXPOSURE_HISTORY_SHORT");
    var result = ExposureSignalEvaluator.decide(rows(100, 100, 100, 110),
        config("PRICE > 0 OR SMA(3) < 0", "HIGHEST(2) < 0"), ExposureRegime.UNKNOWN);
    assertThat(result.indicators()).containsKeys("SMA(3)", "HIGHEST(2)");
  }

  @Test
  void unitLimitsAndInputTypesAreEnforced() {
    var config = config("PRICE > SMA(82, \"M\")", "PRICE < SMA(82, \"M\")");
    config.setSampleFrequency(ExposureSampleFrequency.SAMPLE_MONTH_END);
    ExposureSignalConfigValidator.executable(config);
    config.setEnterExpression("PRICE > SMA(83, \"M\")");
    assertThatThrownBy(() -> ExposureSignalConfigValidator.executable(config)).isInstanceOfSatisfying(
        AlertExpressionException.class, e -> assertThat(e.getKey()).isEqualTo("ALERT_EXPRESSION_HISTORY_LIMIT"));
    // A 200-day average checked only at month end, the case the former frequency-relative period rejected.
    config.setEnterExpression("PRICE > SMA(200) * 1.02");
    config.setExitExpression("PRICE < SMA(200) * 0.98");
    ExposureSignalConfigValidator.executable(config);
    config.setSampleFrequency(ExposureSampleFrequency.SAMPLE_DAILY);
    for (String invalid : List.of("SMA(3)", "PRICE > RS(3)", "DIVYIELD() > 0", "EPS > 0")) {
      config.setEnterExpression(invalid);
      assertThatThrownBy(() -> ExposureSignalConfigValidator.executable(config))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void everyOfferedTemplateIsExecutable() {
    var mapper = new tools.jackson.databind.ObjectMapper();
    for (var preset : ExposureSignalPreset.values()) {
      var config = mapper.convertValue(preset.fieldValues(), ExposureSignalConfig.class);
      config.setSignalBinding(ExposureSignalBinding.SIGNAL_OWN);
      assertThatCode(() -> ExposureSignalConfigValidator.executable(config)).as(preset.name())
          .doesNotThrowAnyException();
    }
  }

  static ExposureSignalConfig config(String enter, String exit) {
    var config = new ExposureSignalConfig();
    config.setSignalBinding(ExposureSignalBinding.SIGNAL_OWN);
    config.setSampleFrequency(ExposureSampleFrequency.SAMPLE_DAILY);
    config.setEnterExpression(enter);
    config.setExitExpression(exit);
    return config;
  }

  private static List<ExposureSignalEvaluator.Sample> rows(double... closes) {
    List<ExposureSignalEvaluator.Sample> rows = new ArrayList<>();
    for (int i = 0; i < closes.length; i++)
      rows.add(new ExposureSignalEvaluator.Sample(1, LocalDate.of(2020, 1, 1).plusDays(i), closes[i], null, null, null,
          null));
    return rows;
  }
}
