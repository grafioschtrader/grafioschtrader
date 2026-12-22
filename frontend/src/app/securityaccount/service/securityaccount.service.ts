import { HttpParams, HttpResourceRequest } from '@angular/common/http';
import { Service } from '@angular/core';
import { Observable } from 'rxjs';
import { catchError } from 'rxjs/operators';
import { FeeModelComparisonResponse } from '../../entities/fee.model.comparison';
import { FxMarkupPreviewRequest, FxQuote } from '../../entities/fx.markup';
import { FxObservationReport } from '../../entities/fx.observation';
import { Securityaccount } from '../../entities/securityaccount';
import type { TradingPeriodTransactionSummary } from '../../entities/trading.period.transaction.summary';
import {
  TransactionCostEstimateRequest,
  TransactionCostEstimateResult
} from '../../entities/transaction.cost.estimate';
import type {
  BondStructure,
  CommodityStructure,
  CountryAllocation,
  LookThrough,
  LookThroughOverlap
} from '../../entities/view/look.through';
import type { SectorAllocation } from '../../entities/view/sector.allocation';
import type { SecurityPositionGrandSummary } from '../../entities/view/security.position.grand.summary';
import { BaseSettings } from '../../lib/base.settings';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { ServiceEntityUpdate } from '../../lib/edit/service.entity.update';
import { AppHelper } from '../../lib/helper/app.helper';
import { AuthServiceWithLogout } from '../../lib/login/service/base.auth.service.with.logout';
import { AppSettings } from '../../shared/app.settings';

@Service()
export class SecurityaccountService
  extends AuthServiceWithLogout<Securityaccount>
  implements ServiceEntityUpdate<Securityaccount>
{
  /** Builds the cancellable read used by signal-driven views and observable callers. */
  getPositionSummarySecurityaccountRequest(
    idSecurityaccount: number,
    group: string,
    includeClosedPosition: boolean,
    untilDate: Date
  ) {
    return {
      url: `${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/${idSecurityaccount}/securityaccountsummary/${group}`,
      ...AppHelper.getOptionsWithIncludeClosedPositionAndUntilDate(
        includeClosedPosition,
        untilDate,
        this.prepareHeaders()
      )
    } satisfies HttpResourceRequest;
  }

  /** Builds the cancellable read used by signal-driven views and observable callers. */
  getSecurityPositionSummaryPortfolioRequest(
    idPortfolio: number,
    group: string,
    includeClosedPosition: boolean,
    untilDate: Date
  ) {
    return {
      url: `${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/${idPortfolio}/portfoliosecurityaccountsummary/${group}`,
      ...AppHelper.getOptionsWithIncludeClosedPositionAndUntilDate(
        includeClosedPosition,
        untilDate,
        this.prepareHeaders()
      )
    } satisfies HttpResourceRequest;
  }

  /**
   * Splits the account values of the tenant or of one portfolio across economic sectors. Available only while the
   * sector feature is switched on.
   *
   * @param idPortfolio - Portfolio to evaluate, null for all portfolios of the tenant
   * @param untilDate - Valuation date
   * @param includeCash - Whether the cash balances are a row and part of the denominator
   * @param macroGroups - Whether the sectors are combined into their macro groups
   * @returns The rows with their contributions, the coverage and the publication dates of the classification
   */
  getSectorAllocation(
    idPortfolio: number | null,
    untilDate: Date,
    includeCash: boolean,
    macroGroups: boolean
  ): Observable<SectorAllocation> {
    const scope = idPortfolio == null ? 'tenantsectorallocation' : `${idPortfolio}/portfoliosectorallocation`;
    const options = AppHelper.getOptionsWithUntilDate(untilDate, this.prepareHeaders());
    options.params = options.params.append('includeCash', includeCash).append('macroGroups', macroGroups);
    return this.httpClient
      .get<SectorAllocation>(`${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/${scope}`, options)
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Looks through the positions of the tenant or of one portfolio to the companies behind them: direct equities and
   * the identified holdings of the funds, followed by the rows that close the amounts on the denominator. Available
   * only while the sector feature is switched on.
   *
   * @param idPortfolio - Portfolio to evaluate, null for all portfolios of the tenant
   * @param untilDate - Valuation date
   * @param includeCash - Whether the cash balances are a row and part of the denominator
   * @returns The companies, the funds, the closing rows and the concentration figures
   */
  getLookThrough(idPortfolio: number | null, untilDate: Date, includeCash: boolean): Observable<LookThrough> {
    const scope = idPortfolio == null ? 'tenantlookthrough' : `${idPortfolio}/portfoliolookthrough`;
    const options = AppHelper.getOptionsWithUntilDate(untilDate, this.prepareHeaders());
    options.params = options.params.append('includeCash', includeCash);
    return this.httpClient
      .get<LookThrough>(`${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/${scope}`, options)
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Reads the countries of the positions of the tenant or of one portfolio.
   *
   * @param idPortfolio - Portfolio of the active tenant; null for all its portfolios
   * @param untilDate - Valuation date
   * @param includeCash - The cash accounts are part of the denominator
   * @returns The country rows and the rows closing them on the denominator
   */
  getCountryAllocation(
    idPortfolio: number | null,
    untilDate: Date,
    includeCash: boolean
  ): Observable<CountryAllocation> {
    const scope = idPortfolio == null ? 'tenantcountries' : `${idPortfolio}/portfoliocountries`;
    const options = AppHelper.getOptionsWithUntilDate(untilDate, this.prepareHeaders());
    options.params = options.params.append('includeCash', includeCash);
    return this.httpClient
      .get<CountryAllocation>(`${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/${scope}`, options)
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Reads the bond structure (issuer type and market class) of the tenant or of one portfolio.
   *
   * @param idPortfolio - Portfolio of the active tenant; null for all its portfolios
   * @param untilDate - Valuation date
   * @returns The bond structure rows, class totals and coverage figures
   */
  getBondStructure(idPortfolio: number | null, untilDate: Date): Observable<BondStructure> {
    const scope = idPortfolio == null ? 'tenantbondstructure' : `${idPortfolio}/portfoliobondstructure`;
    const options = AppHelper.getOptionsWithUntilDate(untilDate, this.prepareHeaders());
    return this.httpClient
      .get<BondStructure>(`${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/${scope}`, options)
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Reads the two-level commodity structure of the tenant or of one portfolio.
   *
   * @param idPortfolio - Portfolio of the active tenant; null for all its portfolios
   * @param untilDate - Valuation date
   * @param groupOnly - True to aggregate individual commodities to their economic commodity group
   * @returns The commodity rows, group totals and gross coverage figures
   */
  getCommodityStructure(
    idPortfolio: number | null,
    untilDate: Date,
    groupOnly: boolean
  ): Observable<CommodityStructure> {
    const scope = idPortfolio == null ? 'tenantcommoditystructure' : `${idPortfolio}/portfoliocommoditystructure`;
    const options = AppHelper.getOptionsWithUntilDate(untilDate, this.prepareHeaders());
    options.params = options.params.append('groupOnly', groupOnly);
    return this.httpClient
      .get<CommodityStructure>(`${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/${scope}`, options)
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Pairwise overlap of the held funds with a composition, for the tenant or one portfolio.
   *
   * @param idPortfolio - Portfolio to evaluate, null for all portfolios of the tenant
   * @param untilDate - Valuation date
   * @returns The funds and one cell per pair of funds
   */
  getLookThroughOverlap(idPortfolio: number | null, untilDate: Date): Observable<LookThroughOverlap> {
    const scope = idPortfolio == null ? 'tenantlookthroughoverlap' : `${idPortfolio}/portfoliolookthroughoverlap`;
    const options = AppHelper.getOptionsWithUntilDate(untilDate, this.prepareHeaders());
    return this.httpClient
      .get<LookThroughOverlap>(`${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/${scope}`, options)
      .pipe(catchError(this.handleError.bind(this)));
  }

  getFxObservations(idAccount: number): Observable<FxObservationReport> {
    return this.httpClient
      .get<FxObservationReport>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/${idAccount}/fxobservations`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  getSecurityPositionSummaryTenant(
    group: string,
    includeClosedPosition: boolean,
    untilDate: Date
  ): Observable<SecurityPositionGrandSummary> {
    return this.httpClient
      .get<SecurityPositionGrandSummary>(
        `${BaseSettings.API_ENDPOINT}` + `${AppSettings.SECURITYACCOUNT_KEY}/tenantsecurityaccountsummary/${group}`,
        AppHelper.getOptionsWithIncludeClosedPositionAndUntilDate(
          includeClosedPosition,
          untilDate,
          this.prepareHeaders()
        )
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * The same positions and cash accounts as the asset class report, grouped by the buckets of one strategy and
   * extended with target share, actual share, deviation and the recommended action.
   *
   * @param idAlgoTop - The strategy whose allocation the portfolio is compared against
   * @param includeClosedPosition - Whether positions that are no longer held are listed
   * @param untilDate - Requested valuation day; the backend moves it back to the last completed day when needed and
   *                    reports what it used in valuationDate
   * @returns The report with the allocation comparison written onto every row, group and total
   */
  getRebalancingSummaryTenant(
    idAlgoTop: number,
    includeClosedPosition: boolean,
    untilDate: Date
  ): Observable<SecurityPositionGrandSummary> {
    return this.httpClient
      .get<SecurityPositionGrandSummary>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/` +
          `tenantsecurityaccountsummary/rebalancing/${idAlgoTop}`,
        AppHelper.getOptionsWithIncludeClosedPositionAndUntilDate(
          includeClosedPosition,
          untilDate,
          this.prepareHeaders()
        )
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  getSecurityPositionSummaryPortfolio(
    idPortfolio: number,
    group: string,
    includeClosedPosition: boolean,
    untilDate: Date
  ): Observable<SecurityPositionGrandSummary> {
    const { url, ...options } = this.getSecurityPositionSummaryPortfolioRequest(
      idPortfolio,
      group,
      includeClosedPosition,
      untilDate
    );
    return this.httpClient
      .get<SecurityPositionGrandSummary>(url, options)
      .pipe(catchError(this.handleError.bind(this)));
  }

  getPositionSummarySecurityaccount(
    idSecurityaccount: number,
    group: string,
    includeClosedPosition: boolean,
    untilDate: Date
  ): Observable<SecurityPositionGrandSummary> {
    const { url, ...options } = this.getPositionSummarySecurityaccountRequest(
      idSecurityaccount,
      group,
      includeClosedPosition,
      untilDate
    );
    return this.httpClient
      .get<SecurityPositionGrandSummary>(url, options)
      .pipe(catchError(this.handleError.bind(this)));
  }

  getTransactionSummaries(idSecuritycashAccount: number): Observable<TradingPeriodTransactionSummary[]> {
    return this.httpClient
      .get<TradingPeriodTransactionSummary[]>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/${idSecuritycashAccount}/transactionsummaries`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * The security accounts that may be named as trading priority of an algo node: those whose trading periods allow the
   * instrument type. The backend reads the type from the instrument, else from the asset class; with neither, as for a
   * custom category, every security account of the tenant is returned.
   *
   * @param idSecuritycurrency - The instrument of an algo security node, if any
   * @param idAssetClass - The asset class of an algo asset class node, if any
   * @returns Options keyed by the security account id, labelled 'portfolio / account'
   */
  getAlgoAccountOptions(
    idSecuritycurrency?: number | null,
    idAssetClass?: number
  ): Observable<ValueKeyHtmlSelectOptions[]> {
    let params = new HttpParams();
    if (idSecuritycurrency != null) {
      params = params.set('idSecuritycurrency', idSecuritycurrency.toString());
    } else if (idAssetClass != null) {
      params = params.set('idAssetClass', idAssetClass.toString());
    }
    return this.httpClient
      .get<ValueKeyHtmlSelectOptions[]>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/algoaccountoptions`,
        { headers: this.prepareHeaders(), params }
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  update(securityaccount: Securityaccount): Observable<Securityaccount> {
    return this.updateEntity(securityaccount, securityaccount.idSecuritycashAccount, AppSettings.SECURITYACCOUNT_KEY);
  }

  getFeeModelComparison(
    idSecuritycashAccount: number,
    excludeZeroCost: boolean
  ): Observable<FeeModelComparisonResponse> {
    return this.httpClient
      .get<FeeModelComparisonResponse>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/${idSecuritycashAccount}/feemodelcomparison`,
        { headers: this.prepareHeaders(), params: { excludeZeroCost: excludeZeroCost.toString() } }
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  estimateCostFromYaml(request: TransactionCostEstimateRequest): Observable<TransactionCostEstimateResult> {
    return this.httpClient
      .post<TransactionCostEstimateResult>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/estimatecostyaml`,
        request,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  estimateFxMarkup(request: FxMarkupPreviewRequest): Observable<FxQuote> {
    return this.httpClient
      .post<FxQuote>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/estimatefxmarkupyaml`,
        request,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  deleteSecurityaccount(idSecuritycashaccount: number) {
    return this.httpClient
      .delete(
        `${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYACCOUNT_KEY}/${idSecuritycashaccount}`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }
}
