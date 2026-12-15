import type { Security } from '../../entities/security';
import type { SecurityActionAllotmentGtnet } from '../../securitycurrency/model/instrument-defect';
import {
  savedTarget,
  type SpinOffAllotment,
  type SpinOffLookupTarget,
  type SpinOffTaxTreatmentDe
} from './security-action.model';

/** Upper bound of the targets of one spin-off, the same as on the server. */
export const MAX_SPIN_OFF_ALLOTMENTS = 10;

/**
 * One row of the allotment table of the spin-off dialog. Allocations are edited as percentages; a target is either a
 * saved instrument or an ISIN with a trading currency that the server looks up when the spin-off is saved.
 */
export interface SpinOffAllotmentRow {
  rowKey: number | null;
  idSecurityActionAllotment: number | null;
  /** The saved instrument of the target, null while it is given by ISIN and currency only */
  securityNew: Security | null;
  name: string | null;
  isinNew: string | null;
  currency: string | null;
  fromFactor: number | null;
  toFactor: number | null;
  costAllocationPercent: number | null;
  costAllocationSource: string | null;
  taxTreatmentDe: SpinOffTaxTreatmentDe | null;
  costAllocationDePercent: number | null;
}

/** Treatments that move a share of the parent's German cost basis to the new shares. */
export function splitsCost(treatment: SpinOffTaxTreatmentDe | null): boolean {
  return treatment === 'COST_SPLIT' || treatment === 'UNDETERMINED';
}

/** A row for a stored allotment. */
export function rowOfAllotment(allotment: SpinOffAllotment, rowKey: number): SpinOffAllotmentRow {
  const security = savedTarget(allotment);
  return {
    rowKey,
    idSecurityActionAllotment: allotment.idSecurityActionAllotment,
    securityNew: security,
    name: security?.name ?? null,
    isinNew: allotment.isinNew,
    currency: allotment.securityNew?.currency ?? null,
    fromFactor: allotment.fromFactor,
    toFactor: allotment.toFactor,
    costAllocationPercent: allotment.costAllocation == null ? null : allotment.costAllocation * 100,
    costAllocationSource: allotment.costAllocationSource,
    taxTreatmentDe: allotment.taxTreatmentDe,
    costAllocationDePercent: allotment.costAllocationDe == null ? null : allotment.costAllocationDe * 100
  };
}

/**
 * A row for a delivered security of a spin-off that another GTNet instance recorded. It names the target by ISIN and
 * currency only; the server looks it up or creates it when the spin-off is saved.
 */
export function rowOfGtnetAllotment(allotment: SecurityActionAllotmentGtnet, rowKey: number): SpinOffAllotmentRow {
  return {
    rowKey,
    idSecurityActionAllotment: null,
    securityNew: null,
    name: null,
    isinNew: allotment.isinNew,
    currency: allotment.currencyNew,
    fromFactor: allotment.fromFactor,
    toFactor: allotment.toFactor,
    costAllocationPercent: allotment.costAllocation == null ? null : allotment.costAllocation * 100,
    costAllocationSource: allotment.costAllocationSource,
    taxTreatmentDe: allotment.taxTreatmentDe,
    costAllocationDePercent: allotment.costAllocationDe == null ? null : allotment.costAllocationDe * 100
  };
}

/**
 * The share of the parent's cost that stays with the parent, {@code 1 - sum q_k}, and the share of its German cost,
 * {@code 1 - sum q_k^DE} over the targets that split the cost. Missing allocations count as 0.
 */
export function remainingShares(rows: SpinOffAllotmentRow[]): { parent: number; tax: number } {
  let economic = 0;
  let german = 0;
  for (const row of rows) {
    economic += row.costAllocationPercent ?? 0;
    if (splitsCost(row.taxTreatmentDe)) {
      german += row.costAllocationDePercent ?? row.costAllocationPercent ?? 0;
    }
  }
  return { parent: 1 - economic / 100, tax: 1 - german / 100 };
}

/**
 * Checks the rows the way the server will, so that saving is offered only for a valid distribution.
 *
 * @return the key of the first violated rule, null when the rows are valid
 */
export function validateAllotmentRows(rows: SpinOffAllotmentRow[]): string | null {
  if (rows.length === 0) return 'SPIN_OFF_CHILD_REQUIRED';
  if (rows.length > MAX_SPIN_OFF_ALLOTMENTS) return 'SPIN_OFF_TOO_MANY_TARGETS';
  const targets = new Set<string>();
  for (const row of rows) {
    const key = targetKey(row);
    if (key == null) return 'SPIN_OFF_CHILD_REQUIRED';
    if (targets.has(key)) return 'SPIN_OFF_TARGET_DUPLICATE';
    targets.add(key);
    if (!(row.fromFactor && row.fromFactor > 0 && row.toFactor && row.toFactor > 0)) return 'SPIN_OFF_RATIO_REQUIRED';
    if (!isPercent(row.costAllocationPercent) || row.taxTreatmentDe == null) return 'SPIN_OFF_ALLOCATION_REQUIRED';
    if (
      row.costAllocationDePercent != null &&
      (!splitsCost(row.taxTreatmentDe) || !isPercent(row.costAllocationDePercent))
    )
      return 'SPIN_OFF_ALLOCATION_DE_INVALID';
  }
  const remaining = remainingShares(rows);
  return remaining.parent > 0 && remaining.tax > 0 ? null : 'SPIN_OFF_ALLOCATION_SUM';
}

/**
 * Converts the rows into allotments for the server. A percentage that still equals the stored allocation keeps the
 * stored fraction, so a correction does not change a value the administrator did not touch.
 */
export function allotmentsOfRows(rows: SpinOffAllotmentRow[], stored: SpinOffAllotment[]): SpinOffAllotment[] {
  return rows.map((row) => {
    const previous = stored.find((a) => a.idSecurityActionAllotment === row.idSecurityActionAllotment);
    return {
      idSecurityActionAllotment: row.idSecurityActionAllotment,
      securityNew: row.securityNew?.idSecuritycurrency ? row.securityNew : lookupSecurity(row.currency),
      isinNew: row.securityNew?.idSecuritycurrency
        ? (row.securityNew.isin ?? null)
        : (row.isinNew?.trim().toUpperCase() ?? null),
      fromFactor: row.fromFactor,
      toFactor: row.toFactor,
      costAllocation: fraction(row.costAllocationPercent, previous?.costAllocation),
      costAllocationSource: row.costAllocationSource || null,
      taxTreatmentDe: row.taxTreatmentDe,
      costAllocationDe: fraction(row.costAllocationDePercent, previous?.costAllocationDe)
    };
  });
}

/** Identity of the target of a row: its instrument id, or ISIN and currency; null when neither is complete. */
function targetKey(row: SpinOffAllotmentRow): string | null {
  const id = row.securityNew?.idSecuritycurrency;
  if (id != null) return 'id' + id;
  return row.isinNew && row.currency ? row.isinNew.trim().toUpperCase() + '/' + row.currency : null;
}

/** What a target to be looked up carries: only its trading currency. */
function lookupSecurity(currency: string | null): SpinOffLookupTarget {
  return { currency };
}

function isPercent(value: number | null): boolean {
  return value != null && value > 0 && value < 100;
}

function fraction(percent: number | null, stored: number | null | undefined): number | null {
  if (percent == null) return null;
  return stored != null && percent === stored * 100 ? stored : percent / 100;
}
