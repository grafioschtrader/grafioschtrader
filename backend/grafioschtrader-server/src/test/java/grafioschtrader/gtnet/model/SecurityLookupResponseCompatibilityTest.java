package grafioschtrader.gtnet.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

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
 * earlier version knows no {@code securityActions}; it must ignore the field rather than reject the whole response,
 * which is shown here with a field this version does not know either.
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
  @DisplayName("A security without actions sends no securityActions field")
  void emptyActionsAreNotSent() {
    SecurityGtnetLookupDTO security = new SecurityGtnetLookupDTO();
    security.setIsin("LU0259321452");
    assertThat(objectMapper.writeValueAsString(security)).doesNotContain("securityActions");
  }
}
