package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.Objects;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;

import grafiosch.BaseConstants;
import grafioschtrader.types.DistributionFrequency;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(description = """
    The correction of one defective security or currency pair. What is missing here stays as it is. Allowed are the end
    alone, or one of: single price connectors, another stock exchange with its connectors, the marking as without price
    data. The latter three can be combined with a dividend connector and a distribution frequency""")
public record ConnectorCorrection(@NotNull Integer idSecuritycurrency, @Valid NewConnector history,
    @Valid NewConnector intraday, @Valid NewConnector dividend, @Schema(description = """
        The end offered for the security, only for an administrator. Refused when the security is held or has a
        later price or transaction""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate activeToDate,
    @Schema(description = """
        The stock exchange offered for the security with its connectors, only for an
        administrator""") @Valid NewListing listing, @Schema(description = """
        The marking as without price data offered for the security, only for an
        administrator""") @Valid NoPriceData noPriceData, @Schema(description = """
        The distribution frequency offered for the security. DF_NONE excludes a dividend
        connector""") DistributionFrequency distributionFrequency) {

  @Schema(description = "A connector with its URL extension, null when the connector needs none")
  public record NewConnector(@NotBlank @Size(max = 35) String idConnector, @Size(max = 254) String urlExtension) {
  }

  @Schema(description = "Another stock exchange with the connectors that deliver the prices there")
  public record NewListing(@NotBlank @Size(max = 4) String mic, @NotNull @Valid NewConnector history,
      @Schema(description = "Null removes the present intraday connector") @Valid NewConnector intraday) {
  }

  @Schema(description = "The marking of a security as without price data")
  public record NoPriceData(@NotNull @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate noDataSince,
      @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate noTradingSince) {
  }

  /** Whether the parts can be saved together. */
  @JsonIgnore
  @AssertTrue(message = "{gt.defect.correction.combination}")
  public boolean isCombinationAllowed() {
    boolean connectors = history != null || intraday != null;
    long priceParts = Stream.of(connectors, listing != null, noPriceData != null).filter(Boolean::booleanValue).count();
    boolean dividendPart = dividend != null || distributionFrequency != null;
    return activeToDate != null ? priceParts == 0 && !dividendPart
        : priceParts <= 1 && !(distributionFrequency == DistributionFrequency.DF_NONE && dividend != null);
  }

  /** Whether it contains something that is accepted only while the last search still offers it. */
  boolean needsOffer() {
    return Stream.of(listing, noPriceData, distributionFrequency).anyMatch(Objects::nonNull);
  }

  /** Whether it changes the security itself; the marking as without price data is stored apart from it. */
  public boolean changesSecurity() {
    return Stream.of(history, intraday, dividend, activeToDate, listing, distributionFrequency)
        .anyMatch(Objects::nonNull);
  }
}
