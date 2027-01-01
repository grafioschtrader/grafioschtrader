package grafioschtrader.calendar;

import java.util.Locale;
import java.util.Objects;

import org.apache.commons.lang3.SerializationUtils;
import org.apache.commons.lang3.StringUtils;

import com.fasterxml.jackson.annotation.JsonProperty;

import grafioschtrader.entities.TradingCalendarRuleSet;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A trading calendar rule set that is not stored yet. The descriptions are what a language model gets to see. The YAML
 * stays text, because its notes and comments belong to the rule set.
 */
@Schema(description = "Draft of a rule set that calculates the days on which a stock exchange is closed")
public record TradingCalendarRuleSetDraft(
    @Schema(description = "Unique name, usually that of the exchange, 2 to 64 characters") String name,
    @JsonProperty(required = false) @Schema(description = """
        Market identifier code of the exchange, 4 characters, used by one rule set only. Leave it out for rules that \
        belong to no single exchange""") String mic, @JsonProperty(required = false) @Schema(description = """
        Id of a rule set whose rules apply here as well. additionalClosures and openDates of that set are not \
        inherited""") Integer idExtendsRuleSet, @JsonProperty(required = false) @Schema(description = """
        The rules as YAML, as the guide describes them, at most 20000 characters. May be left out only with \
        idExtendsRuleSet""") String ruleYaml) {

  public static final int MAX_LENGTH_RULE_YAML = 20_000;

  /** The draft names another MIC than the stored rule set, whose MIC can no longer change. */
  public static class MicFixedException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final String mic;

    MicFixedException(String mic) {
      super("The MIC " + mic + " cannot be changed");
      this.mic = mic;
    }

    public String getMic() {
      return mic;
    }
  }

  /** Name and MIC without surrounding blanks, the MIC in upper case and null instead of empty. */
  public TradingCalendarRuleSetDraft {
    name = StringUtils.trim(name);
    mic = StringUtils.trimToNull(mic);
    mic = mic == null ? null : mic.toUpperCase(Locale.ROOT);
    ruleYaml = normalizeYaml(ruleYaml);
  }

  public static TradingCalendarRuleSetDraft of(TradingCalendarRuleSet ruleSet) {
    return new TradingCalendarRuleSetDraft(ruleSet.getName(), ruleSet.getMic(), ruleSet.getIdExtendsRuleSet(),
        ruleSet.getRuleYaml());
  }

  /**
   * Builds the unsaved rule set.
   *
   * @param stored the rule set this draft replaces, which stays as it is; null for a new one
   * @return a copy with the values of the draft
   * @throws MicFixedException when the draft changes or removes the MIC of the stored rule set
   */
  public TradingCalendarRuleSet toRuleSet(TradingCalendarRuleSet stored) {
    TradingCalendarRuleSet ruleSet = stored == null ? new TradingCalendarRuleSet() : SerializationUtils.clone(stored);
    if (ruleSet.getMic() != null && !ruleSet.getMic().equals(mic)) {
      throw new MicFixedException(ruleSet.getMic());
    }
    ruleSet.setName(name);
    ruleSet.setMic(mic);
    ruleSet.setIdExtendsRuleSet(idExtendsRuleSet);
    // Other line ends alone would rebuild calendars
    if (!Objects.equals(normalizeYaml(ruleSet.getRuleYaml()), ruleYaml)) {
      ruleSet.setRuleYaml(ruleYaml);
    }
    return ruleSet;
  }

  /** Line ends and blank text make no difference to the rules. */
  private static String normalizeYaml(String ruleYaml) {
    return StringUtils.isBlank(ruleYaml) ? null : ruleYaml.replace("\r\n", "\n");
  }
}
