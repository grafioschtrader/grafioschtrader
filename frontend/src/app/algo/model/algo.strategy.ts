import { Exclude } from 'class-transformer';
import { AlgoTreeName } from '../../entities/view/algo.tree.name';
import { AlgoStrategyImplementationType } from '../../shared/types/algo.strategy.implementation.type';
import { AlgoRuleStrategy } from './algo.rule.strategy';

export class AlgoStrategy extends AlgoRuleStrategy implements AlgoTreeName {
  /** Display translation added by the table translation helper. */
  algoStrategyImplementations$?: string;
  algoStrategyImplementations: AlgoStrategyImplementationType | string | null = null;
  activatable: boolean = true;
  /** Live notifications in the assigned monitoring hierarchy; ignored by replay. */
  alertEnabled = true;
  /** The alert switches itself off after its first notification; only the alert types know it. */
  notifyOnce = false;
  /** UTC time of the notification with which the alert switched itself off; set by the server only. */
  notifiedOnceAt: string | null = null;
  strategyConfig: string | null = null;

  @Exclude()
  getNameByLanguage(language: string): string | undefined {
    return this['algoStrategyImplementations$'];
  }

  /** The six strategy types that are alerts, the same set as AlgoAlertEvaluationCoordinator.isAlertType. */
  static readonly ALERT_TYPES: readonly string[] = [
    AlgoStrategyImplementationType[AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_ABSOLUTE_PRICE],
    AlgoStrategyImplementationType[AlgoStrategyImplementationType.AS_HOLDING_TOP_GAIN_LOSE],
    AlgoStrategyImplementationType[AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_PERIOD_PRICE_GAIN_LOSE_PERCENT],
    AlgoStrategyImplementationType[AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_MA_CROSSING],
    AlgoStrategyImplementationType[AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_RSI_THRESHOLD],
    AlgoStrategyImplementationType[AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_EXPRESSION]
  ];

  /** Whether a strategy type, given by name or by number, is one of the alert types that can notify once. */
  static isAlertType(type: AlgoStrategyImplementationType | string | null | undefined): boolean {
    const name = typeof type === 'number' ? AlgoStrategyImplementationType[type] : type;
    return name != null && AlgoStrategy.ALERT_TYPES.includes(name);
  }
}
