package grafioschtrader.gtnet.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.types.SecurityActionType;

/**
 * A security action offered to other GTNet instances must not name a private security of a tenant, and an action of
 * another instance is recognised by type, old ISIN and date only.
 */
class SecurityActionGtnetDTOTest {

  private static final LocalDate DATE = LocalDate.of(2020, 3, 2);

  private static Security security(String isin, Integer idTenantPrivate) {
    Security security = new Security();
    security.setIsin(isin);
    security.setCurrency("USD");
    security.setIdTenantPrivate(idTenantPrivate);
    return security;
  }

  private static SecurityAction isinChange(Security successor) {
    SecurityAction action = new SecurityAction();
    action.setActionType(SecurityActionType.ISIN_CHANGE);
    action.setIsinOld("LU0259321452");
    action.setIsinNew(successor.getIsin());
    action.setSecurityNew(successor);
    action.setActionDate(DATE);
    return action;
  }

  private static SecurityAction spinOff(Security delivered) {
    SecurityAction action = new SecurityAction();
    action.setActionType(SecurityActionType.SPIN_OFF);
    action.setIsinOld("US3696041033");
    action.setActionDate(DATE);
    SecurityActionAllotment allotment = new SecurityActionAllotment();
    allotment.setSecurityNew(delivered);
    allotment.setIsinNew(delivered.getIsin());
    action.setAllotments(List.of(allotment));
    return action;
  }

  @Test
  @DisplayName("An action naming a private successor or delivered security is not shared")
  void privateSecuritiesAreNotShared() {
    assertThat(SecurityActionGtnetDTO.isShareable(isinChange(security("LU1111111111", null)))).isTrue();
    assertThat(SecurityActionGtnetDTO.isShareable(isinChange(security("LU1111111111", 7)))).isFalse();
    assertThat(SecurityActionGtnetDTO.isShareable(spinOff(security("US2222222222", null)))).isTrue();
    assertThat(SecurityActionGtnetDTO.isShareable(spinOff(security("US2222222222", 7)))).isFalse();
  }

  @Test
  @DisplayName("The wire copy names the successor and delivered securities by ISIN and currency")
  void copiesByIsinAndCurrency() {
    SecurityActionGtnetDTO change = SecurityActionGtnetDTO.of(isinChange(security("LU1111111111", null)));
    assertThat(change.isinNew()).isEqualTo("LU1111111111");
    assertThat(change.currencyNew()).isEqualTo("USD");
    assertThat(change.allotments()).isEmpty();

    SecurityActionGtnetDTO spinOff = SecurityActionGtnetDTO.of(spinOff(security("US2222222222", null)));
    assertThat(spinOff.isinNew()).isNull();
    assertThat(spinOff.allotments()).singleElement()
        .satisfies(a -> assertThat(List.of(a.isinNew(), a.currencyNew())).containsExactly("US2222222222", "USD"));
  }

  @Test
  @DisplayName("Type, old ISIN regardless of case and date identify an action")
  void identifies() {
    SecurityActionGtnetDTO change = SecurityActionGtnetDTO.of(isinChange(security("LU1111111111", null)));
    assertThat(change.identifies(SecurityActionType.ISIN_CHANGE, "lu0259321452", DATE)).isTrue();
    assertThat(change.identifies(SecurityActionType.ISIN_CHANGE, "LU0259321452", DATE.plusDays(1))).isFalse();
    assertThat(change.identifies(SecurityActionType.SPIN_OFF, "LU0259321452", DATE)).isFalse();
  }
}
