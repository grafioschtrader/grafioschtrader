package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;

import grafioschtrader.dto.OutsideActiveRangeDetail;
import grafioschtrader.entities.Security;
import grafioschtrader.types.ActiveRangeDeviationKind;
import grafioschtrader.types.TransactionType;

/**
 * Composes the notice about a security traded and held outside its active range against the real application and
 * library bundles, so a missing key, a broken MessageFormat pattern or an unformatted value fails here rather than in a
 * message a client receives.
 */
class OutsideActiveRangeNoticeComposerTest {

  private final OutsideActiveRangeNoticeComposer composer = new OutsideActiveRangeNoticeComposer(bundles());

  private static ReloadableResourceBundleMessageSource bundles() {
    ReloadableResourceBundleMessageSource source = new ReloadableResourceBundleMessageSource();
    source.setBasenames("classpath:message/messages", "classpath:i18n/messages");
    source.setDefaultEncoding("UTF-8");
    source.setFallbackToSystemLocale(false);
    return source;
  }

  private static Security security() {
    Security security = new Security();
    security.setName("1 HERO 16-26 /Z");
    security.setIsin("CH0123456789");
    security.setCurrency("CHF");
    security.setActiveFromDate(LocalDate.of(2016, 10, 28));
    security.setActiveToDate(LocalDate.of(2026, 10, 28));
    return security;
  }

  private static List<OutsideActiveRangeDetail> rows() {
    return List.of(
        new OutsideActiveRangeDetail(ActiveRangeDeviationKind.BEFORE_START, 11, 80, "Client", "hugo",
            LocalDate.of(2016, 3, 2), TransactionType.ACCUMULATE, 450, 101.25, "Bank A", "Depot A"),
        new OutsideActiveRangeDetail(ActiveRangeDeviationKind.OPEN_AFTER_END, null, 80, "Client", "hugo",
            LocalDate.of(2016, 3, 2), null, 450, null, "Bank A", "Depot A"));
  }

  @Test
  @DisplayName("A German recipient reads the security, the localised transaction, both remedies and the note")
  void germanNotice() {
    String subject = composer.subject(security(), Locale.GERMAN);
    String body = composer.body(security(), rows(), Locale.GERMAN, "Bitte bis Ende Monat.");

    assertThat(subject).isEqualTo("Kursdaten decken Ihren Bestand in 1 HERO 16-26 /Z nicht ab");
    assertThat(body).contains(
        "Wertpapier: 1 HERO 16-26 /Z, ISIN CH0123456789, Währung CHF. Kursdaten gibt es vom 28.10.2016 bis 28.10.2026.",
        "- 02.03.2016: Kaufen, 450 Stück zu 101,25, Portfolio Bank A, Wertpapierkonto Depot A",
        "Der Administrator prüft, ob die fehlenden Kurse",
        "Ihre Position ist noch offen, obwohl das Wertpapier am 28.10.2026 endete:",
        "- 450 Stück, Portfolio Bank A, Wertpapierkonto Depot A",
        "Bitte buchen Sie die Rückzahlung oder den Verkauf.",
        "Bemerkung des Administrators:\nBitte bis Ende Monat.");
    assertNoRawKey(subject + body);
  }

  @Test
  @DisplayName("An English recipient reads the security, the localised transaction, both remedies and the note")
  void englishNotice() {
    String body = composer.body(security(), rows(), Locale.ENGLISH, "Please act by the end of the month.");

    assertThat(composer.subject(security(), Locale.ENGLISH))
        .isEqualTo("Price data does not cover your holding in 1 HERO 16-26 /Z");
    assertThat(body).contains(
        "Security: 1 HERO 16-26 /Z, ISIN CH0123456789, currency CHF. Price data exists from Oct 28, 2016 to Oct 28, 2026.",
        "- Mar 2, 2016: Buy, 450 units at 101.25, portfolio Bank A, securities account Depot A",
        "The administrator checks whether the missing prices",
        "Your position is still open although the security ended on Oct 28, 2026:",
        "Please book the redemption or the sale.",
        "Note from the administrator:\nPlease act by the end of the month.");
    assertNoRawKey(body);
  }

  @Test
  @DisplayName("Without open positions and without a note only the parts that apply appear")
  void onlyApplicablePartsAppear() {
    String body = composer.body(security(), rows().subList(0, 1), Locale.ENGLISH, "  ");

    assertThat(body).contains("You have transactions that are not covered by price data.")
        .doesNotContain("Your position is still open", "Note from the administrator");
    assertThat(body).endsWith("Until this is resolved, the period performance cannot value the affected days.");
  }

  private static void assertNoRawKey(String text) {
    assertThat(text).doesNotContain("gt.outside", "{", "}", "ACCUMULATE", "null");
  }
}
