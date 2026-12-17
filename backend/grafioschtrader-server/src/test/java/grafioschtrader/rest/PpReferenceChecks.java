package grafioschtrader.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;

import grafioschtrader.dto.PpImportReport;
import grafioschtrader.ppimport.PpClientData;
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;
import grafioschtrader.types.TransactionType;

/** Read back independent cash, position, watchlist and quote projections after the HTTP transaction has committed. */
final class PpReferenceChecks {
  private record Expected(Map<String, Double> balances, Map<String, Double> units) {
  }

  private record Account(int id, String name, LocalDate retired) {
  }

  private record Leg(int cash, int depot, int security, LocalDate date, TransactionType type, double amount,
      double units) {
  }

  private final JdbcTemplate jdbc;
  private final NamedParameterJdbcTemplate named;
  private final PpClientData data;
  private final Map<String, Integer> mapped;
  private final Expected expected;
  private final int tenant;

  /**
   * Load the manually checked PP statement, independently of the GT planner.
   *
   * @param jdbc      test database connection
   * @param market    test listings and original source
   * @param tenant    acting tenant
   * @param statement expected balances and booked units
   * @throws IOException when the expected statement is missing
   */
  PpReferenceChecks(JdbcTemplate jdbc, PpReferenceMarket market, int tenant, ClassPathResource statement)
      throws IOException {
    this.jdbc = jdbc;
    this.named = new NamedParameterJdbcTemplate(jdbc);
    this.data = market.source();
    this.mapped = market.selections();
    this.tenant = tenant;
    this.expected = new ObjectMapper().readValue(statement.getContentAsByteArray(), Expected.class);
  }

  /** @return tenant-owned objects and price data that must remain unchanged during a dry run */
  List<Object> snapshot() {
    List<Object> result = new ArrayList<>();
    for (String table : List.of("portfolio", "securitycashaccount", "transaction", "watchlist")) {
      result.add(jdbc.queryForObject("select count(*) from " + table + " where id_tenant=?", Integer.class, tenant));
    }
    result.add(prices());
    return result;
  }

  private List<Map<String, Object>> prices() {
    return named.queryForList("""
        SELECT id_securitycurrency, date, close FROM historyquote
        WHERE id_securitycurrency IN (:ids) ORDER BY id_securitycurrency,date""", Map.of("ids", mapped.values()));
  }

  /**
   * Validate committed rows using only the ids returned by this import.
   *
   * @param report successful commit
   */
  void verify(PpImportReport report) {
    var params = Map.of("ids", report.portfolioIds(), "tenant", tenant);
    var accounts = named.query("""
        SELECT id_securitycash_account,name,active_to_date FROM securitycashaccount
        WHERE id_portfolio IN (:ids) AND id_tenant=:tenant ORDER BY id_securitycash_account""", params,
        (rs, _) -> new Account(rs.getInt(1), rs.getString(2), rs.getObject(3, LocalDate.class)));
    var legs = named.query("""
        SELECT t.id_cash_account,t.id_security_account,t.id_securitycurrency,t.tt_date,t.transaction_type,
               t.cashaccount_amount,t.units
        FROM transaction t JOIN securitycashaccount a ON t.id_cash_account=a.id_securitycash_account
        WHERE a.id_portfolio IN (:ids) AND t.id_tenant=:tenant ORDER BY t.id_transaction""", params,
        (rs, _) -> new Leg(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getObject(4, LocalDate.class),
            TransactionType.getTransactionTypeByValue(rs.getByte(5)), rs.getDouble(6), rs.getDouble(7)));
    assertThat(accounts).hasSize(data.accounts().size() + data.depots().size());
    verifyBalances(accounts, legs);
    verifyPositions(accounts, legs);
    verifyDates(legs);
    verifyWatchlists(report.watchlistIds());
    verifyPrices();
  }

  private void verifyBalances(List<Account> accounts, List<Leg> legs) {
    assertThat(expected.balances().keySet())
        .containsExactlyInAnyOrderElementsOf(data.accounts().stream().map(PpClientData.Account::name).toList());
    // Depots are created first. Long source names such as Foreign Currency Accounts USD and GBP share a prefix.
    for (int i = 0; i < data.accounts().size(); i++) {
      var source = data.accounts().get(i);
      var account = accounts.get(data.depots().size() + i);
      var movements = legs.stream().filter(l -> l.cash() == account.id()).toList();
      assertThat(movements.stream().mapToDouble(Leg::amount).sum()).as(source.name())
          .isCloseTo(expected.balances().get(source.name()), within(1e-7));
      LocalDate last = movements.stream().map(Leg::date).max(LocalDate::compareTo).orElse(null);
      assertThat(account.retired()).as(account.name()).isEqualTo(source.retired() ? last : null);
    }
  }

  private void verifyPositions(List<Account> accounts, List<Leg> legs) {
    Map<Integer, String> depots = accounts.stream().collect(Collectors.toMap(Account::id, Account::name));
    Map<Integer, String> stocks = new HashMap<>();
    data.instruments().stream().filter(s -> mapped.containsKey(s.id()))
        .forEach(s -> stocks.put(mapped.get(s.id()), s.isin().isEmpty() ? s.name() : s.isin()));
    var actual = new HashMap<String, Double>();
    for (var leg : legs) {
      if (leg.type() == TransactionType.ACCUMULATE || leg.type() == TransactionType.REDUCE) {
        String key = depots.get(leg.depot()) + "/" + stocks.get(leg.security());
        actual.merge(key, leg.type() == TransactionType.ACCUMULATE ? leg.units() : -leg.units(), Double::sum);
      }
    }
    assertThat(actual.keySet()).isEqualTo(expected.units().keySet());
    expected.units().forEach((key, units) -> assertThat(actual.get(key)).as(key).isCloseTo(units, within(1e-9)));
  }

  private void verifyDates(List<Leg> legs) {
    List<LocalDate> days = new ArrayList<>();
    for (var b : data.bookings()) {
      int rows = switch (b.kind()) {
      case SECURITY_TRANSFER -> 4;
      case INBOUND_DELIVERY, OUTBOUND_DELIVERY, CASH_TRANSFER -> 2;
      default -> 1;
      };
      days.addAll(Collections.nCopies(rows, b.date()));
    }
    assertThat(legs).extracting(Leg::date).containsExactlyInAnyOrderElementsOf(days);
    if (expected.units().containsKey("Brokerage Account/US0231351067")) {
      assertThat(data.bookings().stream().filter(b -> b.kind() == Kind.PURCHASE)).hasSize(9);
      assertThat(legs).hasSize(109);
    }
  }

  private void verifyWatchlists(List<Integer> ids) {
    assertThat(ids).hasSize(data.watches().size());
    for (int i = 0; i < ids.size(); i++) {
      var members = jdbc.queryForList("select id_securitycurrency from watchlist_sec_cur where id_watchlist=?",
          Integer.class, ids.get(i));
      var wanted = data.watches().get(i).members().stream().map(mapped::get).filter(Objects::nonNull).distinct()
          .toList();
      assertThat(members).containsExactlyInAnyOrderElementsOf(wanted);
    }
  }

  private void verifyPrices() {
    for (var s : data.instruments()) {
      if (!mapped.containsKey(s.id()))
        continue;
      for (var q : s.prices()) {
        if (q.date().getDayOfWeek().getValue() > 5)
          continue;
        double close = switch (s.name()) {
        case "Original" -> 50;
        case "Adjusted" -> 49;
        case "Amazon.com Inc." -> 69.5 / 20;
        default -> q.close();
        };
        assertThat(jdbc.queryForObject("select close from historyquote where id_securitycurrency=? and date=?",
            Double.class, mapped.get(s.id()), q.date())).as(s.name()).isCloseTo(close, within(1e-8));
      }
    }
  }

  /**
   * Run the repository's read-only consistency checker while the imported portfolios still exist.
   *
   * @param user     local test database user
   * @param password test database password, passed through the environment only
   * @throws IOException          if the checker cannot run
   * @throws InterruptedException if the check is cancelled
   */
  void verifyHoldTables(String user, String password) throws IOException, InterruptedException {
    verifyHoldTables(jdbc, tenant, user, password);
  }

  static void verifyHoldTables(JdbcTemplate jdbc, int tenant, String user, String password)
      throws IOException, InterruptedException {
    String database = jdbc.queryForObject("select database()", String.class);
    assertThat(database).isEqualTo("grafioschtrader_t");
    Path root = Path.of("").toAbsolutePath();
    while (root != null && !Files.exists(root.resolve("scripts/check-hold-tables.mjs")))
      root = root.getParent();
    assertThat(root).isNotNull();
    var process = new ProcessBuilder("node", "--input-type=module", "-e", """
        process.argv.push('--password=' + process.env.PP_TEST_DB_PASSWORD);
        await import('./scripts/check-hold-tables.mjs');
        """, "check", "--user=" + user, "--database=" + database, "--tenant=" + tenant).directory(root.toFile())
        .redirectErrorStream(true);
    process.environment().put("PP_TEST_DB_PASSWORD", password);
    var child = process.start();
    String output = new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(child.waitFor()).as(output).isZero();
    assertThat(output.lines().filter(s -> s.strip().equals("clean")).count()).as(output).isEqualTo(3);
  }
}
