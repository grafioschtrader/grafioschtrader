import { HttpResourceRequest } from '@angular/common/http';
import { Service } from '@angular/core';
import { BaseSettings } from '../../lib/base.settings';
import { AuthServiceWithLogout } from '../../lib/login/service/base.auth.service.with.logout';
import { AppSettings } from '../../shared/app.settings';
import { AlgoSimulationRunLog } from '../model/algo-simulation-run-log';

/**
 * Read access to the simulation run log, which only administrators may see.
 */
@Service()
export class AlgoSimulationRunLogService extends AuthServiceWithLogout<AlgoSimulationRunLog> {
  /** The newest rows of the log, newest first. */
  getRunLogRequest() {
    return {
      url: `${BaseSettings.API_ENDPOINT}${AppSettings.ALGO_SIMULATION_RUN_LOG_KEY}`,
      headers: this.prepareHeaders()
    } satisfies HttpResourceRequest;
  }
}
