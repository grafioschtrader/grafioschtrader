import { TenantBaseId } from '../../lib/entities/tenant.base.id';
import { AlgoStrategy } from './algo.strategy';
import { Exclude, Type } from 'class-transformer';

/**
 * The allocation range a node works with, resolved by the server: an explicit limit where the user set one, otherwise
 * the limit derived from the rebalancing configuration and the role of the node. A derived limit is null when the
 * hierarchy has no rebalancing configuration to derive it from.
 */
export interface ResolvedRange {
  lower: number | null;
  upper: number | null;
  lowerExplicit: boolean;
  upperExplicit: boolean;
  /** STRATEGIC, OWNED or SIGNAL; translated with the prefix ALLOCATION_ROLE_. */
  role: string;
}

export abstract class AlgoTopAssetSecurity extends TenantBaseId {
  public idAlgoAssetclassSecurity: number | null = null;
  public percentage: number | null = null;
  /** Optional lower limit of the allocation range, parent-relative like percentage; null means derived. */
  public lowerPercentage: number | null = null;
  /** Optional upper limit of the allocation range, parent-relative like percentage; null means derived. */
  public upperPercentage: number | null = null;
  /** Effective range as the server resolves it; read-only and only filled by the hierarchy view. */
  public resolvedRange?: ResolvedRange | null;

  @Type(() => AlgoStrategy)
  public algoStrategyList: AlgoStrategy[] = [];

  @Exclude()
  get idTree(): string {
    return 'l' + this.idAlgoAssetclassSecurity;
  }

  @Exclude()
  public getId(): number | null {
    return this.idAlgoAssetclassSecurity;
  }

  public abstract getChildList(): AlgoTopAssetSecurity[] | null;
}

/** Requires the persisted parent of an editor or simulation dialog. */
export function requireAlgoNodeId(node: AlgoTopAssetSecurity): number {
  const id = node.idAlgoAssetclassSecurity;
  if (id == null) throw new Error('This Algo operation requires a persisted hierarchy node.');
  return id;
}
