package grafioschtrader.calendar;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A trading calendar rule set that is not stored yet. The descriptions are what a language model gets to see. The YAML
 * stays text, because its notes and comments belong to the rule set.
 */
@Schema(description = "Draft of a rule set that calculates the days on which a stock exchange is closed")
public record TradingCalendarRuleSetDraft(
    @Schema(description = "Unique name, usually that of the exchange, 2 to 64 characters") String name,
    @Schema(description = """
        Market identifier code of the exchange, 4 characters, used by one rule set only. Leave it out for rules that \
        belong to no single exchange""", requiredMode = Schema.RequiredMode.NOT_REQUIRED) String mic,
    @Schema(description = """
        Id of a rule set whose rules apply here as well. additionalClosures and openDates of that set are not \
        inherited""", requiredMode = Schema.RequiredMode.NOT_REQUIRED) Integer idExtendsRuleSet,
    @Schema(description = """
        The rules as YAML, as the guide describes them, at most 20000 characters. May be left out only with \
        idExtendsRuleSet""", requiredMode = Schema.RequiredMode.NOT_REQUIRED) String ruleYaml) {

  public static final int MAX_LENGTH_RULE_YAML = 20_000;
}
