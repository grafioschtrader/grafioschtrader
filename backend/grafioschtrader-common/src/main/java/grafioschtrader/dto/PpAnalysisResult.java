package grafioschtrader.dto;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafioschtrader.types.PpFindingCode;
import grafioschtrader.types.PpSplitBasis;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    Read-only Portfolio Performance analysis. All references to source objects are PP identifiers.
    Amounts use the major currency of the corresponding account.""")
public record PpAnalysisResult(@Schema(description = "Detected container and encryption format.") String format,
    @Schema(description = "PP file schema version.") int version,
    @Schema(description = "Suggested reporting currency from PP.") String baseCurrency,
    @Schema(description = "Grouped source operations by type.") List<BookingCount> counts,
    @Schema(description = "Connected components before merges.") List<Proposal> portfolios,
    @Schema(description = "Listings needed by bookings or watchlists.") List<InstrumentMatch> securities,
    @Schema(description = "Currency pairs missing in GT.") List<String> missingPairs,
    @Schema(description = "Source data excluded from import.") List<Count> ignored,
    @Schema(description = "Required rows exceeding current limits.") List<Shortfall> shortfalls,
    @Schema(description = "Localized diagnostics for the current choices.") List<Finding> findings,
    @Schema(description = "Available choices for this user.") Options options,
    @Schema(description = "Zone used for source instants, null for local times.") String zone) {
  @Schema(description = "Synthetic cash movements in account currency.")
  public record CashCompletion(@Schema(description = "Funding deposits") int fundingCount,
      @Schema(description = "Total funding") double fundingSum,
      @Schema(description = "Upward corrections") int depositCount,
      @Schema(description = "Total upward corrections") double depositSum,
      @Schema(description = "Downward corrections") int withdrawalCount,
      @Schema(description = "Total downward corrections") double withdrawalSum) {
  }

  @Schema(description = "Mapping options supplied by GT, including localized plan names.")
  public record Options(@Schema(description = "Localized trading plans.") List<ValueKeyHtmlSelectOptions> plans,
      @Schema(description = "Cost basis overrides available on portfolios.") List<ValueKeyHtmlSelectOptions> methods,
      @Schema(description = "Interpretations of historical share quantities.") List<ValueKeyHtmlSelectOptions> splits,
      @Schema(description = "Interpretations of bond quantities.") List<ValueKeyHtmlSelectOptions> bonds,
      @Schema(description = "Dependent account choices, null during internal validation.") LayoutOptions layout) {
  }

  @Schema(description = "Available mappings after applying the requested portfolio merges.")
  public record LayoutOptions(@Schema(description = "Original groups in proposal order.") List<GroupOptions> groups,
      @Schema(description = "Settlement choices by PP depot.") List<DepotOptions> depots,
      @Schema(description = "Assignments requiring disambiguation.") List<ConnectionOptions> connections) {
  }

  @Schema(description = "Sorted component identity, selected destination and valid merge destinations.")
  public record GroupOptions(@Schema(description = "First UUID in the sorted members list.") String id,
      @Schema(description = "Sorted UUIDs identifying this source component.") List<String> members,
      @Schema(description = "Destination key or null for a root.") String merge,
      @Schema(description = "Permitted root portfolios excluding this component.") List<ValueKeyHtmlSelectOptions> targets) {
  }

  @Schema(description = "Settlement retained only if still allowed by the component and the PP reference.")
  public record DepotOptions(@Schema(description = "PP depot UUID.") String id,
      @Schema(description = "Display name of the depot.") String name,
      @Schema(description = "Reference or valid previous selection, null if unassigned.") String settlement,
      @Schema(description = "Permitted cash accounts after merges.") List<ValueKeyHtmlSelectOptions> accounts) {
  }

  @Schema(description = "Ambiguous account assignment for one depot and currency after merging.")
  public record ConnectionOptions(@Schema(description = "PP depot UUID.") String depot,
      @Schema(description = "Display name of the depot.") String name,
      @Schema(description = "Currency shared by these accounts.") String currency,
      @Schema(description = "Previous selection or null if no longer valid.") String cash,
      @Schema(description = "Eligible cash accounts for this currency.") List<ValueKeyHtmlSelectOptions> accounts) {
  }

  @Schema(description = "PP booking count after grouping linked entries and corresponding GT operations.")
  public record BookingCount(@Schema(description = "Source PP booking kind.") String type,
      @Schema(description = "Number of distinct operations after pairing transfers.") int count,
      @Schema(description = "GT transaction types generated by one operation.") String operations) {
  }

  @Schema(description = "One connected component with the default and most frequent account currency.")
  public record Proposal(@Schema(description = "Suggested unique portfolio name.") String name,
      @Schema(description = "Default reporting currency.") String currency,
      @Schema(description = "Most common cash currency, null without cash accounts.") String frequentCurrency,
      @Schema(description = "Accounts joined by trades or references.") List<AccountRow> accounts) {
  }

  @Schema(description = "A cash or securities account. Only cash accounts have a balance.")
  public record AccountRow(@Schema(description = "PP account UUID.") String uuid,
      @Schema(description = "Name within the proposed portfolio.") String name,
      @Schema(description = "True for a securities account.") boolean depot,
      @Schema(description = "Cash currency, null for a depot.") String currency,
      @Schema(description = "Closing cash balance in major units, null for a depot.") Double balance,
      @Schema(description = "Balance was below zero at least once.") boolean negative,
      @Schema(description = "PP marked this account as closed.") boolean retired,
      @Schema(description = "PP reference account UUID, empty if unset and null for cash accounts.") String reference,
      @Schema(description = "Source platform name") String platform,
      @Schema(description = "Generated cash movements") CashCompletion completion) {
  }

  @Schema(description = "A PP instrument and visible GT candidates. Proposals must be eligible for the selected use.")
  public record InstrumentMatch(@Schema(description = "PP instrument UUID.") String uuid,
      @Schema(description = "Source name.") String name,
      @Schema(description = "Required listing currency.") String currency,
      @Schema(description = "ISIN or empty string.") String isin,
      @Schema(description = "Ticker symbol or empty string.") String ticker,
      @Schema(description = "German security identifier or empty string.") String wkn,
      @Schema(description = "Counter currency of a PP exchange rate, otherwise empty.") String targetCurrency,
      @Schema(description = "Visible GT listings, including hints in other currencies.") List<Candidate> candidates,
      @Schema(description = "Evidence for the share basis selection.") SplitFinding split,
      @Schema(description = "True when a bond denomination is required.") boolean bond,
      @Schema(description = "Price comparisons for the selected listing.") List<Ratio> ratios,
      @Schema(description = "True if only watchlists use this instrument, allowing omission.") boolean watchOnly,
      @Schema(description = "Quote source") String feed,
      @Schema(description = "May omit this instrument and its bookings") boolean excludable, @Schema(description = """
          The source does not state the listing currency, so a GT security in any currency is accepted and its \
          currency replaces the proposed one.""") boolean currencyOpen,
      @Schema(description = "Trading venue named by the source, empty when unknown.") String exchange) {
    public InstrumentMatch(String uuid, String name, String currency, String isin, String ticker, String wkn,
        String targetCurrency, List<Candidate> candidates, SplitFinding split, boolean bond, List<Ratio> ratios,
        boolean watchOnly, String feed, boolean excludable) {
      this(uuid, name, currency, isin, ticker, wkn, targetCurrency, candidates, split, bond, ratios, watchOnly, feed,
          excludable, false, "");
    }
  }

  @Schema(description = "Booking amount divided by the market value at the latest available adjusted close.")
  public record Ratio(@Schema(description = "Source booking UUID.") String uuid,
      @Schema(description = "Booking day in the source calendar.") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate date,
      @Schema(description = "Gross value divided by market value, null without a usable close.") Double factor) {
  }

  @Schema(description = "A visible security. Other currencies and ticker matches are hints.")
  public record Candidate(@Schema(description = "GT listing identifier.") int idSecuritycurrency,
      @Schema(description = "GT security name.") String name,
      @Schema(description = "Trading currency.") String currency,
      @Schema(description = "Exact eligible match or explicitly selected listing.") boolean proposed) {
  }

  @Schema(description = "Counts of historical bookings by share basis. A tie leaves the proposal open.")
  public record SplitFinding(@Schema(description = "Trades supporting original shares.") int original,
      @Schema(description = "Trades supporting adjusted shares.") int adjusted,
      @Schema(description = "Trades providing ambiguous evidence.") int undecided,
      @Schema(description = "Suggested share basis, null for a tie or no evidence.") PpSplitBasis proposal) {
  }

  @Schema(description = "Localized category and number of excluded items.")
  public record Count(@Schema(description = "Localized exclusion category.") String label,
      @Schema(description = "Number of excluded entries.") int count) {
  }

  @Schema(description = "Additional rows required and available under the current user's effective limit.")
  public record Shortfall(@Schema(description = "Entity or watchlist affected.") String entity,
      @Schema(description = "Additional capacity needed.") int required,
      @Schema(description = "Remaining capacity for this user.") int available) {
  }

  @Schema(description = "Localized diagnostic with source context. Errors block a subsequent import.")
  public record Finding(@Schema(description = "True for a blocking error.") boolean error,
      @Schema(description = "Source context or empty when global.") String source,
      @Schema(description = "Localized explanation.") String message,
      @Schema(description = "Stable diagnostic code, null for repository errors without a PP category.") PpFindingCode code) {
    public Finding(boolean error, String source, String message) {
      this(error, source, message, null);
    }
  }
}
