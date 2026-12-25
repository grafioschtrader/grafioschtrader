package grafioschtrader.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.SimulationSourceRepository;
import grafioschtrader.service.AlgoReplayInputs.ReplayAction;
import grafioschtrader.service.AlgoReplayInputs.ReplayAllotment;
import grafioschtrader.service.SpinOffLegs.TargetInput;
import grafioschtrader.test.start.GTforTest;
import grafioschtrader.types.SecurityActionType;

//@formatter:off
/**
 * Lists every recorded security action of a real database as a replay freezes it: the captured prices with their days,
 * the exchange rates, the fraction price, the reason why it could not be booked, and the value of one old unit on the
 * last close before the action and after it. A large difference points to a wrong ratio or price, which should be
 * corrected before any run books the action. It asserts nothing and is a maintainer utility, skipped unless the client
 * whose settlement accounts provide the currencies is named:
 *
 * <pre>
 * cd backend
 * mvn -pl grafioschtrader-server test -Dtest=AlgoReplayActionInputsReportTest -Dgt.replay.actions.report.tenant=7
 * </pre>
 *
 * <p>
 * <b>{@code @ActiveProfiles("prod")} is not optional.</b> Without an explicit profile the context boots the test
 * bootstrap and {@code V1__schema.sql} drops every table of the target database. Nothing here writes; the test runs in
 * a transaction that is rolled back.
 * </p>
 */
//@formatter:on
@SpringBootTest(classes = GTforTest.class)
@ActiveProfiles("prod")
@Transactional(readOnly = true)
class AlgoReplayActionInputsReportTest {

  private static final String TENANT_PROPERTY = "gt.replay.actions.report.tenant";

  @Autowired
  private AlgoReplayActionInputs actionInputs;
  @Autowired
  private AlgoReplayInputs replayInputs;
  @Autowired
  private SecurityActionJpaRepository actions;
  @Autowired
  private SecuritysplitJpaRepository splits;
  @Autowired
  private HistoryquoteJpaRepository quotes;
  @Autowired
  private SecurityActionSupport support;
  @Autowired
  private SimulationSourceRepository source;

  @Test
  void listRecordedActions() {
    String tenantProperty = System.getProperty(TENANT_PROPERTY);
    if (tenantProperty == null) {
      return;
    }
    Integer idTenant = Integer.valueOf(tenantProperty);
    List<SecurityAction> recorded = actions.findAllByOrderByActionDateDesc();
    if (recorded.isEmpty()) {
      System.out.println("No security action is recorded");
      return;
    }
    LocalDate opening = recorded.getLast().getActionDate().minusDays(1);
    LocalDate end = LocalDate.now().minusDays(1);
    var scope = actionInputs.scope(recorded.stream().map(SecurityAction::getSecurityOld).distinct().toList(), List.of(),
        opening, end);
    var accounts = source.securityaccounts(idTenant);
    var inputs = replayInputs.capture(false, false, 0, idTenant, scope.securities().values(), accounts,
        source.cashaccounts(idTenant), opening, end);
    List<ReplayAction> captured = actionInputs.capture(inputs, scope, accounts, opening, end);
    for (int i = 0; i < captured.size(); i++) {
      print(scope.actions().get(i), captured.get(i), scope.securities());
    }
    System.out.printf("%nActions: %d, not bookable: %d%n", captured.size(),
        captured.stream().filter(action -> action.unavailable() != null).count());
  }

  private void print(SecurityAction action, ReplayAction frozen, Map<Integer, Security> securities) {
    System.out.printf("%n%s %s %s (%s)%n", frozen.date(), frozen.type(), action.getSecurityOld().getName(),
        action.getSecurityOld().getCurrency());
    System.out.printf("  ratio %s : %s, contained %s, old price %s, new price %s on %s, cash %s, fraction price %s%n",
        frozen.fromFactor(), frozen.toFactor(), frozen.containedInUnits(), frozen.oldPrice(), frozen.newPrice(),
        frozen.newPriceDate(), frozen.cashAmount(), frozen.fractionPrice());
    frozen.allotments().forEach(target -> System.out.printf("  target %s %d : %d, price %s on %s%n",
        securities.get(target.idSecurity()).getName(), target.fromFactor(), target.toFactor(), target.price(),
        target.priceDate()));
    frozen.rates().forEach(rate -> System.out.printf("  rate %s -> %s on %s: %s%n", rate.from(), rate.to(), rate.date(),
        rate.multiplier()));
    Double after = valueAfter(action, frozen, securities);
    if (frozen.type() == SecurityActionType.SPIN_OFF) {
      System.out.printf("  history basis %s, history factor %s, g %s%n", action.getHistoryBasis(),
          action.getHistoryFactor(), after == null ? null : frozen.oldPrice() / after);
    }
    Double before = quotes
        .findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc(frozen.idOld(), frozen.date().minusDays(1))
        .map(quote -> quote.getClose() * splitFactor(frozen.idOld(), frozen.date())).orElse(null);
    System.out.printf("  one old unit before %s, after %s, difference %s%n", before, after,
        before == null || after == null ? "?" : "%.2f %%".formatted((after / before - 1) * 100));
    if (frozen.unavailable() != null) {
      System.out.printf("  NOT BOOKABLE: %s %s%n", frozen.unavailable().key(), frozen.unavailable().arguments());
    }
  }

  /** What one old unit became, in its currency; an ISIN change is valued with the first close of its successor. */
  private Double valueAfter(SecurityAction action, ReplayAction frozen, Map<Integer, Security> securities) {
    return switch (frozen.type()) {
    case ISIN_CHANGE -> {
      if (frozen.newPriceDate() == null) {
        yield frozen.oldPrice();
      }
      double close = quotes.findByIdSecuritycurrencyAndDate(frozen.idNew(), frozen.newPriceDate()).orElseThrow()
          .getClose() * splitFactor(frozen.idNew(), frozen.date());
      double units = frozen.containedInUnits() ? 1 : frozen.toFactor() / (double) frozen.fromFactor();
      yield close * units * support.exchangeRate(action.getSecurityNew().getCurrency(),
          action.getSecurityOld().getCurrency(), frozen.newPriceDate()).multiplier();
    }
    case SPIN_OFF -> frozen.oldPrice() == null || frozen.allotments().stream().anyMatch(t -> t.price() == null) ? null
        : SpinOffLegs.theoreticalParentClose(frozen.oldPrice(),
            frozen.allotments().stream().map(target -> target(action, target, securities)).toList());
    case MERGER -> {
      double cash = frozen.cashAmount() == null ? 0 : frozen.cashAmount();
      if (frozen.idNew() == null) {
        yield cash;
      }
      yield frozen.newPrice() == null ? null
          : cash + frozen.newPrice() * frozen.toFactor() / frozen.fromFactor()
              * support.exchangeRate(action.getSecurityNew().getCurrency(), action.getSecurityOld().getCurrency(),
                  frozen.date()).multiplier();
    }
    };
  }

  private TargetInput target(SecurityAction action, ReplayAllotment target, Map<Integer, Security> securities) {
    double rate = support.exchangeRate(securities.get(target.idSecurity()).getCurrency(),
        action.getSecurityOld().getCurrency(), target.priceDate()).multiplier();
    return new TargetInput(target.idSecurity(), target.toFactor() / (double) target.fromFactor(), target.price(), rate,
        0);
  }

  private double splitFactor(Integer idSecurity, LocalDate date) {
    return Securitysplit.calcSplitFatorForFromDate(splits.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecurity),
        date);
  }
}
