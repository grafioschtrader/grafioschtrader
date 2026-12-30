package grafioschtrader.gtnet.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import grafioschtrader.gtnet.model.msg.SecurityLookupResponseMsg;
import grafioschtrader.types.SecurityActionType;
import tools.jackson.databind.ObjectMapper;

/**
 * A GTNet peer reads a security lookup response with the object mapper Spring Boot configures. An instance of an
 * earlier version knows no {@code securityActions} and no {@code mergers}; it must ignore such a field rather than
 * reject the whole response, which is shown here with a field this version does not know either.
 */
@SpringBootTest(classes = JacksonAutoConfiguration.class)
@ActiveProfiles("test")
class SecurityLookupResponseCompatibilityTest {

  @Autowired
  private ObjectMapper objectMapper;

  @Test
  @DisplayName("A response with an unknown field is read, and the security actions arrive")
  void unknownFieldIsIgnored() {
    String json = """
        {"securities":[{"isin":"LU0259321452","currency":"USD","fieldOfALaterVersion":{"x":1},
          "securityActions":[{"actionType":"ISIN_CHANGE","actionDate":"2020-03-02","isinOld":"LU0259321452",
            "isinNew":"LU1111111111","currencyNew":"USD","fromFactor":1,"toFactor":1,"allotments":[]}]}]}""";

    SecurityLookupResponseMsg response = objectMapper.readValue(json, SecurityLookupResponseMsg.class);

    SecurityGtnetLookupDTO security = response.securities.getFirst();
    assertThat(security.getIsin()).isEqualTo("LU0259321452");
    assertThat(security.getSecurityActions()).singleElement().satisfies(a -> {
      assertThat(a.actionType()).isEqualTo(SecurityActionType.ISIN_CHANGE);
      assertThat(a.actionDate()).isEqualTo(LocalDate.of(2020, 3, 2));
    });
  }

  @Test
  @DisplayName("A merger arrives in its own list, beside the security actions")
  void mergersArriveApart() {
    String json = """
        {"securities":[{"isin":"US83088V1026","currency":"USD",
          "mergers":[{"actionDate":"2021-07-21","isinOld":"US83088V1026","currencyOld":"USD",
            "isinNew":"US79466L3024","currencyNew":"USD","fromFactor":1250,"toFactor":97,"cashAmount":26.79,
            "fractionPrice":240.0}]}]}""";

    SecurityGtnetLookupDTO security = objectMapper.readValue(json, SecurityLookupResponseMsg.class).securities
        .getFirst();
    assertThat(security.getSecurityActions()).isEmpty();
    assertThat(security.getMergers()).singleElement().satisfies(m -> {
      assertThat(m.actionDate()).isEqualTo(LocalDate.of(2021, 7, 21));
      assertThat(m.cashAmount()).isEqualTo(26.79);
      assertThat(m.toFactor()).isEqualTo(97);
    });
  }

  @Test
  @DisplayName("A security without actions sends neither securityActions nor mergers")
  void emptyActionsAreNotSent() {
    SecurityGtnetLookupDTO security = new SecurityGtnetLookupDTO();
    security.setIsin("LU0259321452");
    assertThat(objectMapper.writeValueAsString(security)).doesNotContain("securityActions").doesNotContain("mergers");
  }

  @Test
  @DisplayName("No splits and unknown splits stay apart, and a split travels with its three values only")
  void splits() {
    SecurityGtnetLookupDTO security = new SecurityGtnetLookupDTO();
    assertThat(objectMapper.writeValueAsString(security)).doesNotContain("\"splits\"");
    security.setSplits(List.of());
    assertThat(objectMapper.writeValueAsString(security)).contains("\"splits\":[]");
    security.setSplits(List.of(new SplitGtnetDTO(LocalDate.of(2020, 8, 31), 1, 4)));
    String json = objectMapper.writeValueAsString(security);
    assertThat(json).contains("\"splits\":[{\"splitDate\":\"2020-08-31\",\"fromFactor\":1,\"toFactor\":4}]");
    assertThat(objectMapper.readValue(json, SecurityGtnetLookupDTO.class).getSplits()).isEqualTo(security.getSplits());
  }
}
