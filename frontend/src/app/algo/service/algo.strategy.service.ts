import { AuthServiceWithLogout } from '../../lib/login/service/base.auth.service.with.logout';
import { Service } from '@angular/core';
import { Observable } from 'rxjs';
import type { InputAndShowDefinitionStrategy } from '../model/input.and.show.definition.strategy';
import { AppSettings } from '../../shared/app.settings';
import { catchError } from 'rxjs/operators';
import { AlgoStrategyImplementationType } from '../../shared/types/algo.strategy.implementation.type';
import { AlgoStrategy } from '../model/algo.strategy';
import { DeleteService } from '../../lib/datashowbase/delete.service';
import { ServiceEntityUpdate } from '../../lib/edit/service.entity.update';
import { AlgoLevelType } from '../model/algo.top';
import { BaseSettings } from '../../lib/base.settings';

@Service()
export class AlgoStrategyService
  extends AuthServiceWithLogout<AlgoStrategy>
  implements DeleteService, ServiceEntityUpdate<AlgoStrategy>
{
  getStrategiesForLevel(algoLevelType: AlgoLevelType): Observable<AlgoStrategyImplementationType[]> {
    return this.httpClient
      .get<AlgoStrategyImplementationType[]>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.ALGO_STRATEGY_KEY}/level/${algoLevelType}`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  getUnusedStrategiesForManualAdding(idAlgoAssetclassSecurity: number): Observable<AlgoStrategyImplementationType[]> {
    return this.httpClient
      .get<AlgoStrategyImplementationType[]>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.ALGO_STRATEGY_KEY}/unusedsrategies/${idAlgoAssetclassSecurity}`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  getFormDefinitionsByAlgoStrategy(
    algoStrategyImplementations: AlgoStrategyImplementationType
  ): Observable<InputAndShowDefinitionStrategy> {
    return this.httpClient
      .get<InputAndShowDefinitionStrategy>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.ALGO_STRATEGY_KEY}/form/${algoStrategyImplementations}`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  public update(algoStrategy: AlgoStrategy): Observable<AlgoStrategy> {
    return this.updateEntity(algoStrategy, algoStrategy.idAlgoRuleStrategy, AppSettings.ALGO_STRATEGY_KEY);
  }

  /** Updates only the live alert preference, without resaving strategy configuration. */
  setAlertEnabled(id: number, alertEnabled: boolean): Observable<AlgoStrategy> {
    return this.httpClient
      .patch<AlgoStrategy>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.ALGO_STRATEGY_KEY}/${id}/alert-enabled`,
        { alertEnabled },
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Changes only whether an alert notifies once; its condition and crossing baselines stay as they are. */
  setNotifyOnce(id: number, notifyOnce: boolean): Observable<AlgoStrategy> {
    return this.httpClient
      .patch<AlgoStrategy>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.ALGO_STRATEGY_KEY}/${id}/notify-once`,
        { notifyOnce },
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  public deleteEntity(idAlgoStrategy: number): Observable<any> {
    return this.httpClient
      .delete(`${BaseSettings.API_ENDPOINT}${AppSettings.ALGO_STRATEGY_KEY}/${idAlgoStrategy}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }
}
