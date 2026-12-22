package grafioschtrader.gtnet.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.types.MergerTaxTreatmentDe;
import grafioschtrader.types.SecurityActionType;

/**
 * A merger offered to other GTNet instances must not name a private successor, carries no German tax treatment, and a
 * merger of another instance is recognised by old ISIN and date only.
 */
class MergerGtnetDTOTest {

  private static final LocalDate DATE = LocalDate.of(2021, 7, 21);

  private static Security security(String isin, String currency, Integer idTenantPrivate) {
    Security security = new Security();
    security.setIsin(isin);
    security.setCurrency(currency);
    security.setIdTenantPrivate(idTenantPrivate);
    return security;
  }

  private static SecurityAction merger(Security successor) {
    SecurityAction action = new SecurityAction();
    action.setActionType(SecurityActionType.MERGER);
    action.setSecurityOld(security("US83088V1026", "USD", null));
    action.setIsinOld("US83088V1026");
    action.setActionDate(DATE);
    action.setCashAmount(26.79);
    if (successor != null) {
      action.setSecurityNew(successor);
      action.setIsinNew(successor.getIsin());
      action.setFromFactor(1250);
      action.setToFactor(97);
      action.setFractionPrice(240.0);
      action.setMergerTaxTreatmentDe(MergerTaxTreatmentDe.SHARE_SWAP);
    }
    return action;
  }

  @Test
  @DisplayName("A private successor is not shared, a takeover in cash only is")
  void privateSuccessorIsNotShared() {
    assertThat(MergerGtnetDTO.isShareable(merger(security("US79466L3024", "USD", null)))).isTrue();
    assertThat(MergerGtnetDTO.isShareable(merger(security("US79466L3024", "USD", 7)))).isFalse();
    assertThat(MergerGtnetDTO.isShareable(merger(null))).isTrue();
  }

  @Test
  @DisplayName("The wire copy names both securities by ISIN and currency and keeps the terms")
  void copiesTheTerms() {
    MergerGtnetDTO dto = MergerGtnetDTO.of(merger(security("US79466L3024", "USD", null)));
    assertThat(dto).isEqualTo(
        new MergerGtnetDTO(DATE, "US83088V1026", "USD", "US79466L3024", "USD", 1250, 97, 26.79, 240.0, null));

    MergerGtnetDTO cashOnly = MergerGtnetDTO.of(merger(null));
    assertThat(cashOnly.isinNew()).isNull();
    assertThat(cashOnly.currencyNew()).isNull();
    assertThat(cashOnly.cashAmount()).isEqualTo(26.79);
  }

  @Test
  @DisplayName("Old ISIN regardless of case and date identify a merger")
  void identifies() {
    MergerGtnetDTO dto = MergerGtnetDTO.of(merger(null));
    assertThat(dto.identifies("us83088v1026", DATE)).isTrue();
    assertThat(dto.identifies("US83088V1026", DATE.plusDays(1))).isFalse();
    assertThat(dto.identifies("US79466L3024", DATE)).isFalse();
  }
}
