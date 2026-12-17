package grafioschtrader.ppimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.context.ApplicationContext;

import grafiosch.entities.User;
import grafioschtrader.dto.PpAnalysisResult.Shortfall;
import grafioschtrader.entities.Security;
import grafioschtrader.ppimport.PpClientData.Instrument;
import grafioschtrader.ppimport.PpClientData.Quote;

/** Exercises the package-local price planner and writer in the resource test's rollback transaction. */
public final class PpPriceFixture {
  private PpPriceFixture() {
  }

  /**
   * Map two PP instruments to a single manual security, including a day already stored in GT.
   *
   * @param context  test application with real repositories
   * @param user     owner of the price changes
   * @param security manual test security
   * @param day      first missing weekday, followed by a second gap and an existing close
   * @throws Exception if the import cannot save the prices
   */
  public static void importPrices(ApplicationContext context, User user, Security security, LocalDate day)
      throws Exception {
    var writer = context.getBean(PpWatchlistsAndPrices.class);
    var prices = List.of(new Quote(day, 100), new Quote(day.plusDays(1), 110), new Quote(day.plusDays(2), 120));
    var instruments = List.of("a", "b").stream()
        .map(id -> new Instrument(id, id, security.getCurrency(), "", "", "", "", "", false, prices, List.of()))
        .toList();
    var data = new PpClientData(70, "EUR", List.of(), List.of(), instruments, List.of(), List.of(), Map.of(), Map.of());
    var shortfalls = new ArrayList<Shortfall>();
    var plan = writer.plan(user, data, Map.of("a", security, "b", security), shortfalls,
        (error, source, code) -> assertThat(error).as("%s %s", source, code).isFalse(), day.plusDays(3));
    assertThat(shortfalls).isEmpty();
    assertThat(plan.prices()).hasSize(2);
    assertThat(plan.edits()).isOne();
    writer.save(user, plan);
  }
}
