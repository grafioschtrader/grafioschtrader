package grafioschtrader.service;

import java.time.LocalDate;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.Transaction;
import grafioschtrader.exceptions.TransactionLimitExceededException;
import grafioschtrader.service.AlgoMeanReversionDecisionService.Decision;
import grafioschtrader.service.AlgoMeanReversionScopeEvaluator.Proposal;
import grafioschtrader.types.AlgoEventType;
import grafioschtrader.types.TransactionType;

/**
 * Evaluates mean-reversion scopes for each replay trading day and books their actionable fills through the replay
 * booking and simulation adapter path.
 */
@Service
public class AlgoReplayMeanReversionExecutor {

  private final AlgoMeanReversionScopeEvaluator evaluator;
  private final AlgoMeanReversionSimulationAdapter simulationAdapter;
  private final AlgoReplayBooking booking;
  private final AlgoReplayCalendar calendar;
  private final TransactionTemplate transactionTemplate;

  public AlgoReplayMeanReversionExecutor(AlgoMeanReversionScopeEvaluator evaluator,
      AlgoMeanReversionSimulationAdapter simulationAdapter, AlgoReplayBooking booking, AlgoReplayCalendar calendar,
      TransactionTemplate transactionTemplate) {
    this.evaluator = evaluator;
    this.simulationAdapter = simulationAdapter;
    this.booking = booking;
    this.calendar = calendar;
    this.transactionTemplate = transactionTemplate;
  }

  /** Counts active mean-reversion scopes of a hierarchy once at run start so empty hierarchies skip daily checks. */
  int countActiveScopes(Integer idOwnerTenant, Integer idAlgoTop, AlgoReplayMarketData market) {
    Integer count = transactionTemplate
        .execute(_ -> evaluator.countActiveMeanReversion(idOwnerTenant, idAlgoTop, market));
    return count == null ? 0 : count;
  }

  void applyProposals(AlgoReplayState state, LocalDate date) {
    if (!state.meanReversionConfigured) {
      return;
    }
    // The evaluation is the one step that brings no transaction of its own, and it reads across several repositories.
    // It is given one so that it keeps working on a single persistence context; it is closed again before the first
    // fill, because a transaction still open here would be the one the fill waits for.
    List<Proposal> proposals = transactionTemplate.execute(_ -> evaluator.evaluate(state.idTenant(),
        state.tenant.getIdParentTenant(), state.algoTop.getId(), date, state.market));
    for (Proposal proposal : proposals) {
      Decision decision = proposal.decision();
      Security security = proposal.scope().security();
      state.includeSecurity(security);
      if (state.market.conversionPending(security.getId(), date)) {
        continue;
      }
      AlgoEventType type = decision.actionable() ? AlgoEventType.DECISION
          : decision.action() == AlgoMeanReversionDecisionService.Action.UNAVAILABLE ? AlgoEventType.UNAVAILABLE
              : AlgoEventType.BLOCKED;
      state.write(type, date, proposal.scope().strategy().getId(), security.getId(), decision.quantity(),
          decision.price(), proposal.amount(), state.tenant.getCurrency(), decision.rationale());
      if (decision.actionable() && calendar.isTradableOn(state, security, date)) {
        bookProposalFill(state, date, proposal);
      }
    }
  }

  private void bookProposalFill(AlgoReplayState state, LocalDate date, Proposal proposal) {
    Decision decision = proposal.decision();
    Security security = proposal.scope().security();
    try {
      boolean buy = decision.increasesExposure() ? decision.direction() > 0 : decision.direction() < 0;
      Transaction fill = booking.book(state, security, proposal.scope().strategy().getId(), decision.quantity(),
          buy ? TransactionType.ACCUMULATE : TransactionType.REDUCE, date);
      fill = simulationAdapter.fill(proposal.context(), decision,
          state.run.getIdSimulationResult() + ":" + decision.identity(), fill);
      state.costs.committed(fill);
      state.fx.committed(fill.getAlgoFillId(), state.pendingFx);
      if (state.custody != null) {
        state.custody.committed(fill, state.pendingCustodyCredit);
      }
      state.taxes.committed(state.pendingTax, security.getId(), fill.getIdSecurityaccount(),
          fill.getTransactionTime().toLocalDate(), fill.getAlgoFillId());
      state.accounts.remember(security,
          new AlgoReplayAccounts.Booking(fill.getIdSecurityaccount(), fill.getCashaccount()));
      state.roundTrips.add(proposal.scope().strategy().getId(), security.getId(), fill.getTransactionType(),
          fill.getUnits(), fill.getQuotation(), fill.getTransactionCost(), fill.getTaxCost(),
          fill.getAssetInvestmentValue1(), fill.getTransactionDate());
      state.write(AlgoEventType.FILL, fill.getTransactionTime().toLocalDate(), proposal.scope().strategy().getId(),
          security.getId(), fill.getUnits(), fill.getQuotation(), fill.getCashaccountAmount(),
          fill.getCashaccount().getCurrency(), decision.rationale(), state.fx.details(fill.getAlgoFillId(), null));
    } catch (TransactionLimitExceededException | AlgoReplayFx.Failure e) {
      throw e;
    } catch (Exception e) {
      if (e.getMessage() != null && e.getMessage().contains("REPLAY_CUSTODY_FAILED")) {
        throw new IllegalArgumentException(e.getMessage(), e);
      }
      state.write(AlgoEventType.UNAVAILABLE, date, proposal.scope().strategy().getId(), security.getId(), null, null,
          null, null, AlgoReplayBooking.rationaleOf(e), booking.detailsOf(e, state.locale));
    }
  }
}
