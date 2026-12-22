package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.SecuritySectorAttempt;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/**
 * The decision about a message on a product link the issuer no longer knows, over consecutive attempts of one fund and
 * one dataset, as {@code SectorAttemptService} stores them.
 */
class ProductLinkNoticeTest {
  private static final String STAMP = "a".repeat(64);
  private static final String NEW_STAMP = "b".repeat(64);

  /** The attempt row of one fund and dataset, overwritten by every attempt like in the database. */
  private SecuritySectorAttempt row;

  /** Applies one attempt and tells whether it asks for a message. */
  private boolean attempt(SectorSource source, SectorOutcome outcome, SectorMatchMethod method, String stamp) {
    boolean due = ProductLinkNotice.due(row, source, outcome, method, stamp);
    String noticeStamp = ProductLinkNotice.noticeStamp(row, outcome, due, stamp);
    var next = new SecuritySectorAttempt();
    next.setSource(source);
    next.setOutcome(outcome);
    next.setIdentityStamp(stamp);
    next.setLinkNoticeStamp(noticeStamp);
    row = next;
    return due;
  }

  private boolean notFound(SectorMatchMethod method) {
    return attempt(SectorSource.ISHARES, SectorOutcome.NOT_FOUND, method, STAMP);
  }

  @Test
  @DisplayName("The second NOT_FOUND through the product link or the ISIN asks for a message, the first does not")
  void secondNotFoundIsDue() {
    assertThat(notFound(SectorMatchMethod.PRODUCT_LINK)).isFalse();
    assertThat(notFound(SectorMatchMethod.PRODUCT_LINK)).isTrue();

    row = null;
    assertThat(notFound(SectorMatchMethod.ISIN)).isFalse();
    assertThat(notFound(SectorMatchMethod.ISIN)).isTrue();
  }

  @Test
  @DisplayName("Outages, changed structures, incomplete files and an issuer reference never ask for a message")
  void faultsOfIssuerOrGtAreNotReported() {
    for (SectorOutcome outcome : List.of(SectorOutcome.TRANSIENT_FAILURE, SectorOutcome.STRUCTURE_CHANGED,
        SectorOutcome.INSUFFICIENT)) {
      row = null;
      attempt(SectorSource.ISHARES, outcome, SectorMatchMethod.PRODUCT_LINK, STAMP);
      assertThat(attempt(SectorSource.ISHARES, outcome, SectorMatchMethod.PRODUCT_LINK, STAMP)).as(outcome.name())
          .isFalse();
    }
    row = null;
    notFound(SectorMatchMethod.ISSUER_REF);
    assertThat(notFound(SectorMatchMethod.ISSUER_REF)).isFalse();
  }

  @Test
  @DisplayName("A source that is not the issuer never asks for a message")
  void nonIssuerSourceIsNotReported() {
    attempt(SectorSource.EULERPOOL, SectorOutcome.NOT_FOUND, SectorMatchMethod.ISIN, STAMP);
    assertThat(attempt(SectorSource.EULERPOOL, SectorOutcome.NOT_FOUND, SectorMatchMethod.ISIN, STAMP)).isFalse();
  }

  @Test
  @DisplayName("A changed identity stamp starts the count again")
  void changedStampStartsAgain() {
    notFound(SectorMatchMethod.PRODUCT_LINK);
    assertThat(attempt(SectorSource.ISHARES, SectorOutcome.NOT_FOUND, SectorMatchMethod.PRODUCT_LINK, NEW_STAMP))
        .isFalse();
    assertThat(attempt(SectorSource.ISHARES, SectorOutcome.NOT_FOUND, SectorMatchMethod.PRODUCT_LINK, NEW_STAMP))
        .isTrue();
  }

  @Test
  @DisplayName("No second message follows for the same identity stamp, also after a new link fails again")
  void noSecondMessageForSameStamp() {
    notFound(SectorMatchMethod.PRODUCT_LINK);
    assertThat(notFound(SectorMatchMethod.PRODUCT_LINK)).isTrue();
    assertThat(notFound(SectorMatchMethod.PRODUCT_LINK)).isFalse();
    assertThat(notFound(SectorMatchMethod.PRODUCT_LINK)).isFalse();
    attempt(SectorSource.ISHARES, SectorOutcome.NOT_FOUND, SectorMatchMethod.PRODUCT_LINK, NEW_STAMP);
    assertThat(attempt(SectorSource.ISHARES, SectorOutcome.NOT_FOUND, SectorMatchMethod.PRODUCT_LINK, NEW_STAMP))
        .isTrue();
  }

  @Test
  @DisplayName("A valid answer in between clears the notice, so a later failure is reported again")
  void validAnswerClearsNotice() {
    notFound(SectorMatchMethod.PRODUCT_LINK);
    assertThat(notFound(SectorMatchMethod.PRODUCT_LINK)).isTrue();
    attempt(SectorSource.ISHARES, SectorOutcome.VALID, SectorMatchMethod.PRODUCT_LINK, STAMP);
    assertThat(row.getLinkNoticeStamp()).isNull();
    assertThat(notFound(SectorMatchMethod.PRODUCT_LINK)).isFalse();
    assertThat(notFound(SectorMatchMethod.PRODUCT_LINK)).isTrue();
  }

  @Test
  @DisplayName("Only a usable issuer answer through the product link or the ISIN confirms the link")
  void linkConfirmation() {
    assertThat(ProductLinkNotice.linkConfirmed(SectorSource.XTRACKERS, SectorOutcome.PARTIAL, SectorMatchMethod.ISIN))
        .isTrue();
    assertThat(
        ProductLinkNotice.linkConfirmed(SectorSource.XTRACKERS, SectorOutcome.VALID, SectorMatchMethod.ISSUER_REF))
            .isFalse();
    assertThat(ProductLinkNotice.linkConfirmed(SectorSource.YAHOO, SectorOutcome.VALID, SectorMatchMethod.SYMBOL))
        .isFalse();
  }

  @Test
  @DisplayName("The messages of one run are grouped into one per user, funds ordered by name and not repeated")
  void groupedPerUser() {
    var bond = new ProductLinkNotice(1, 10, "Zeta Bond ETF", "IE00B00000Z1", "https://x/z", SectorSource.ISHARES,
        "HTTP 404");
    var equity = new ProductLinkNotice(2, 10, "alpha Equity ETF", "IE00B00000A1", "https://x/a", SectorSource.ISHARES,
        "HTTP 404");
    var other = new ProductLinkNotice(3, 20, "Other ETF", null, "https://y/o", SectorSource.SPDR, "Empty holdings");

    Map<Integer, List<ProductLinkNotice>> byUser = ProductLinkNotice.byUser(List.of(bond, other, equity, bond));

    assertThat(byUser).containsOnlyKeys(10, 20);
    assertThat(byUser.get(10)).containsExactly(equity, bond);
    assertThat(byUser.get(20)).containsExactly(other);
  }
}
