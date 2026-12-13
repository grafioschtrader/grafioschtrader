package grafioschtrader.reportviews.securityaccount;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import grafioschtrader.reportviews.securityaccount.LookThroughDto.ClosingRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.SourceDto;
import io.swagger.v3.oas.annotations.media.Schema;

/** Country allocation of the positions in the reporting currency. Percentages are percentage points. */
@Schema(description = """
    Exposure of the positions to the countries of the equity issues they hold directly or through funds, with the
    issuer country of a direct bond, and the rows that close it on the denominator: the part without country data,
    leverage offsets, margin instruments and cash. A fund contributes the countries of its identified holdings, never
    its own domicile. The country rows and the closing rows together sum to the denominator before rounding.""")
public record CountryAllocationDto(@Schema(description = "Reporting currency of every amount") String currency,
    @Schema(description = "Account value of the securities, with the cash accounts when requested") double denominator,
    @Schema(description = "The cash accounts are part of the denominator and of the closing rows") boolean includeCash,
    @Schema(description = "Countries by descending amount") List<CountryRowDto> countries,
    @Schema(description = "UNKNOWN_COUNTRY, LEVERAGE_RESIDUAL, OUTSIDE_CLASSIFICATION and CASH, in this order")
    List<ClosingRowDto> closingRows,
    @Schema(description = "Amount attributed to a country in percentage points of the denominator")
    Double countryCoverage,
    @Schema(description = """
        Amount whose country is only a fund's location of risk, because no source names the issuer's country, in
        percentage points of the denominator""") Double locationOfRiskPercentage,
    @Schema(description = "Publication dates and warnings, written at the top level")
    @JsonUnwrapped SectorReportInfoDto sectorInfo) {

  @Schema(description = "Exposure to one country")
  public record CountryRowDto(@Schema(description = "ISO 3166 alpha-2 code") String countryCode,
      @Schema(description = "Signed sum of the contributions") double amount,
      @Schema(description = "Amount in percentage points of the denominator") Double percentage,
      @Schema(description = """
          Part of the amount whose country is only a fund's location of risk, because no source names the issuer's
          country""") double locationOfRiskAmount,
      @Schema(description = """
          Positions contributing to the country. The weight is the summed fraction of a fund in this country and null
          for a position attributed as a whole.""") List<SourceDto> sources) {
  }
}
