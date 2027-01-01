package grafioschtrader.calendar;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.calendar.RuleSetCheck.FindingCode;
import grafioschtrader.calendar.rule.HolidayRuleType;
import grafioschtrader.calendar.rule.Observance;
import grafioschtrader.entities.TradingCalendarRuleSet;
import grafioschtrader.repository.TradingCalendarRuleSetJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The guide for trading calendar rules is complete, and GT accepts its examples. */
@GTIntegrationTestContext
@Transactional
@TestPropertySource(properties = { "g.background.worker.enabled=false", "gt.startup.price.update.task=false" })
class CalendarRuleGuideTest {

  private static final Pattern EXAMPLE = Pattern.compile("```yaml\\n(.*?)```", Pattern.DOTALL);

  @Autowired
  private TradingCalendarRuleSetCheckService checkService;
  @Autowired
  private TradingCalendarRuleSetJpaRepository ruleSets;

  @Test
  @DisplayName("The guide explains every field, rule type and observance")
  void guideIsComplete() throws IOException {
    JsonNode schema = JsonMapper.shared().readTree(read("schemas/trading-calendar-rule-schema.json"));
    List<String> terms = new ArrayList<>(schema.get("properties").propertyNames());
    terms.addAll(schema.at("/$defs/rule/properties").propertyNames());
    Arrays.stream(HolidayRuleType.values()).map(Enum::name).forEach(terms::add);
    Arrays.stream(Observance.values()).map(Enum::name).forEach(terms::add);
    assertThat(terms).hasSizeGreaterThan(25);
    String guide = read("tradingcalendar/guide-rules.md");
    assertThat(terms).allSatisfy(term -> assertThat(guide).contains("`" + term + "`"));
  }

  @Test
  @DisplayName("The examples have no error, and every rule and correction in them has an effect")
  void examplesAreValid() throws IOException {
    List<String> examples = EXAMPLE.matcher(read("tradingcalendar/guide-rules.md")).results()
        .map(match -> match.group(1)).toList();
    assertThat(examples).hasSize(3);
    for (int i = 0; i < examples.size(); i++) {
      var ruleSet = new TradingCalendarRuleSet();
      ruleSet.setName("Example of the guide");
      ruleSet.setRuleYaml(examples.get(i));
      if (i == 2) {
        ruleSet.setIdExtendsRuleSet(ruleSets.findByMic("XNYS").orElseThrow().getId());
      }
      RuleSetCheck check = checkService.check(ruleSet, List.of());
      assertThat(check.hasErrors()).as(check.findings().toString()).isFalse();
      assertThat(check.findings()).extracting(RuleSetCheck.Finding::code)
          .doesNotContain(FindingCode.RULE_WITHOUT_EFFECT);
    }
  }

  private static String read(String resource) throws IOException {
    return new ClassPathResource(resource).getContentAsString(StandardCharsets.UTF_8).replace("\r\n", "\n");
  }
}
