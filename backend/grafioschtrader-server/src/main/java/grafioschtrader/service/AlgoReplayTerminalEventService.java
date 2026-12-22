package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Transaction;
import grafioschtrader.exceptions.TransactionLimitExceededException;
import grafioschtrader.repository.SimulationSourceRepository;
import grafioschtrader.types.AlgoEventType;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.TransactionType;

/**
 * Handles end-of-life events during a historical replay: par redemptions of matured direct bonds and terminal closes of
 * non-margin instruments reaching their captured {@code activeToDate}.
 */
@Service
public class AlgoReplayTerminalEventService {

  private final SimulationSourceRepository source;
  private final AlgoReplayBooking booking;

  public AlgoReplayTerminalEventService(SimulationSourceRepository source, AlgoReplayBooking booking) {
    this.source = source;
    this.booking = booking;
  }

  record PositionHolding(Integer idSecurityaccount, Cashaccount cashaccount, double units) {
  }

  /**
   * Repays matured direct bonds at par and closes other leftover names on or after their captured {@code activeToDate}.
   * Skipped when the snapshot has no life dates, so an old completed run is left as it was.
   */
  void processTerminalEvents(AlgoReplayState state, LocalDate date) {
    List<Integer> due = state.terminalSchedule.due(date);
    if (due.isEmpty()) {
      return;
    }
    // Read before booking, once for the whole day. Each terminal fill affects only its own security, so the other
    // groups stay valid. Reload on the next day so refused closes can retry against the committed ledger.
    Map<Integer, List<Transaction>> ledger = source.transactions(state.idTenant(), date.plusDays(1)).stream()
        .filter(transaction -> transaction.getSecurity() != null)
        .collect(Collectors.groupingBy(transaction -> transaction.getSecurity().getId()));
    for (Integer idSecurity : due) {
      if (processTerminalEvent(state, state.securities.get(idSecurity), date,
          ledger.getOrDefault(idSecurity, List.of()))) {
        state.terminalSchedule.complete(idSecurity);
      }
    }
  }

  /**
   * A completed expiry cannot gain another position: replay orders never fill after the captured life end, and fills on
   * that end date are already in this ledger. A failed close stays pending and rereads its remaining holdings.
   */
  private boolean processTerminalEvent(AlgoReplayState state, Security security, LocalDate date,
      List<Transaction> ledger) {
    if (state.inputs.version() >= 3 && state.inputs.excluded(security.getId())) {
      return true;
    }
    var instrument = state.inputs.instruments().get(security.getId());
    boolean catchUp = instrument.activeToDate().isBefore(date);
    List<PositionHolding> held = terminalHoldings(state, security, date, ledger);
    boolean complete = true;
    if (instrument.directBond()) {
      for (PositionHolding holding : held) {
        try {
          Transaction fill = booking.redeem(state, security, instrument, holding.idSecurityaccount(),
              holding.cashaccount(), holding.units(), date);
          state.write(AlgoEventType.MATURITY_REDEMPTION, date, null, security.getId(), fill.getUnits(),
              fill.getQuotation(), fill.getCashaccountAmount(), fill.getCashaccount().getCurrency(),
              catchUp ? "REPLAY_REDEMPTION_CATCH_UP" : "REPLAY_BOND_REDEEM_AT_PAR",
              state.fx.details(fill.getAlgoFillId(), null));
        } catch (TransactionLimitExceededException | AlgoReplayFx.Failure e) {
          throw e;
        } catch (Exception e) {
          throw new IllegalStateException(AlgoReplayBooking.rationaleOf(e), e);
        }
      }
    } else if (!security.isMarginInstrument()) {
      for (PositionHolding holding : held) {
        try {
          Transaction fill = booking.terminalClose(state, security, holding.idSecurityaccount(), holding.cashaccount(),
              holding.units(), date, instrument.activeToDate());
          state.write(AlgoEventType.TERMINAL_CLOSE, date, null, security.getId(), fill.getUnits(), fill.getQuotation(),
              fill.getCashaccountAmount(), fill.getCashaccount().getCurrency(),
              catchUp ? "REPLAY_TERMINAL_CLOSE_CATCH_UP" : "REPLAY_TERMINAL_CLOSE",
              state.fx.details(fill.getAlgoFillId(), null));
        } catch (TransactionLimitExceededException | AlgoReplayFx.Failure e) {
          throw e;
        } catch (Exception e) {
          complete = false;
          state.write(AlgoEventType.UNAVAILABLE, date, null, security.getId(), null, null, null, null,
              AlgoReplayBooking.rationaleOf(e), booking.detailsOf(e, state.locale));
        }
      }
    }
    return complete;
  }

  /**
   * Holdings at the end of the terminal date. Replay fills are persisted when the decision is made and carry their
   * later fill date, so a fill already scheduled exactly on {@code through} must be closed as well. Income entitlement
   * intentionally keeps using its separate strictly-before-date calculation.
   */
  private List<PositionHolding> terminalHoldings(AlgoReplayState state, Security security, LocalDate through,
      List<Transaction> ledger) {
    var instrument = state.inputs.instruments().get(security.getId());
    List<Securitysplit> splits = instrument == null ? List.of()
        : instrument.splits().stream().map(split -> new Securitysplit(security.getId(), split.date(), split.from(),
            split.to(), CreateType.ADD_MODIFIED_USER)).toList();
    return terminalHoldings(ledger, security, through, splits);
  }

  /**
   * Nets positions on their custody account, regardless of which cash account settled each trade. Otherwise a sale paid
   * into a different cash account leaves a fictitious positive position on the purchase's cash account. Each custody
   * position produces one terminal fill, settled in instrument currency when one of its cash accounts allows it.
   * Historical quantities are expressed on the terminal date's split basis.
   */
  static List<PositionHolding> terminalHoldings(List<Transaction> ledger, Security security, LocalDate through,
      List<Securitysplit> splits) {
    Map<Integer, Double> units = new TreeMap<>();
    Map<Integer, Cashaccount> cash = new HashMap<>();
    Map<Integer, List<Securitysplit>> splitMap = Map.of(security.getId(), splits);
    Comparator<Cashaccount> settlementOrder = Comparator
        .comparingInt((Cashaccount account) -> account.getCurrency().equals(security.getCurrency()) ? 0 : 1)
        .thenComparing(Cashaccount::getId);
    for (Transaction transaction : ledger) {
      if (transaction.getSecurity() == null || !transaction.getSecurity().getId().equals(security.getId())
          || transaction.getIdSecurityaccount() == null || transaction.getCashaccount() == null
          || transaction.getTransactionDate().isAfter(through)) {
        continue;
      }
      TransactionType type = transaction.getTransactionType();
      if (type != TransactionType.ACCUMULATE && type != TransactionType.REDUCE) {
        continue;
      }
      double factor = Securitysplit.calcSplitFatorForFromDateAndToDate(security.getId(),
          transaction.getTransactionDate(), through.plusDays(1), splitMap).fromToDateFactor;
      units.merge(transaction.getIdSecurityaccount(),
          transaction.getUnits() * factor * (type == TransactionType.ACCUMULATE ? 1 : -1), Double::sum);
      cash.merge(transaction.getIdSecurityaccount(), transaction.getCashaccount(),
          (first, second) -> settlementOrder.compare(first, second) <= 0 ? first : second);
    }
    List<PositionHolding> result = new ArrayList<>();
    units.forEach((account, quantity) -> {
      if (quantity > 1e-8) {
        result.add(new PositionHolding(account, cash.get(account), quantity));
      }
    });
    return result;
  }
}
