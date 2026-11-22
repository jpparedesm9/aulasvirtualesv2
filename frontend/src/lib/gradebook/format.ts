/**
 * File: gradebook/format.ts
 *
 * Formatting and reading of grades, points and percentages of the gradebook. Decimals are handled in whole hundredths to add
 * without floating-point errors.
 */

/**
 * Constant: NO_GRADE
 *
 * «Sin nota»: never shown as 0.
 */
export const NO_GRADE = '—';

/**
 * Type: ParsedPoints
 *
 * Result of <parsePoints>.
 */
export type ParsedPoints = { kind: 'empty' } | { kind: 'value'; value: number } | { kind: 'error'; reason: 'not_a_number' | 'too_many_decimals' | 'negative' | 'above_max' };

/**
 * Function: formatPoints
 *
 * Points or a grade on the course scale: 2 decimals with the locale's separator, no thousands separator (like the CSV); <NO_GRADE> if there is no value.
 */
export function formatPoints(value: number | null | undefined, locale: string): string {
  if (value === null || value === undefined) return NO_GRADE;
  return new Intl.NumberFormat(locale, { minimumFractionDigits: 2, maximumFractionDigits: 2, useGrouping: false }).format(value);
}

/**
 * Function: formatPercent
 *
 * A percentage (33.33 → «33,33 %» in Spanish).
 */
export function formatPercent(value: number, locale: string): string {
  return new Intl.NumberFormat(locale, { style: 'percent', maximumFractionDigits: 2 }).format(value / 100);
}

/**
 * Type: ParsedDecimal
 *
 * Result of <parseDecimal>: empty, a value in hundredths or the reason for the error.
 */
export type ParsedDecimal = { kind: 'empty' } | { kind: 'value'; cents: number } | { kind: 'error'; reason: 'not_a_number' | 'too_many_decimals' | 'out_of_range' };

/**
 * Function: parseDecimal
 *
 * A 2-digit decimal typed by the teacher (percentage, maximum points, minimum grade): accepts «33,33» and «33.33». Returns whole hundredths
 * to add without floating-point errors (33,33 + 33,33 + 33,34 = exactly 100,00). `min`/`max` inclusive, in units.
 *
 * Parameters:
 *
 *    raw  - Typed text.
 *    opts - `min` and `max` in units; with `minExclusive` the minimum is not valid.
 */
export function parseDecimal(raw: string, { min, max, minExclusive = false }: { min: number; max: number; minExclusive?: boolean }): ParsedDecimal {
  const text = raw.trim();
  if (text === '') return { kind: 'empty' };
  if (!/^\d+(?:[.,]\d+)?$/.test(text)) return { kind: 'error', reason: /^-/.test(text) ? 'out_of_range' : 'not_a_number' };
  const [whole = '0', decimals = ''] = text.split(/[.,]/);
  const kept = decimals.replace(/0+$/, '');
  if (kept.length > 2) return { kind: 'error', reason: 'too_many_decimals' };
  const cents = Number(whole) * 100 + Number(kept.padEnd(2, '0') || '0');
  if (cents < min * 100 || (minExclusive && cents === min * 100) || cents > max * 100) return { kind: 'error', reason: 'out_of_range' };
  return { kind: 'value', cents };
}

/**
 * Function: formatDecimal
 *
 * A decimal for editing: the locale's separator, no padding zeros («40», «33,33», «12,5»).
 */
export function formatDecimal(value: number, locale: string): string {
  return new Intl.NumberFormat(locale, { maximumFractionDigits: 2, useGrouping: false }).format(value);
}

const NUMBER = /^-?\d+(?:[.,]\d+)?$/;

/**
 * Function: parsePoints
 *
 * What the teacher types in a manual cell: accepts «8,5» and «8.5»; empty clears the grade. The same rules as the server (2
 * decimals, 0..maximum), which is still the one that decides (its 422 is shown the same).
 */
export function parsePoints(raw: string, max: number | null): ParsedPoints {
  const text = raw.trim();
  if (text === '') return { kind: 'empty' };
  if (!NUMBER.test(text)) return { kind: 'error', reason: 'not_a_number' };
  const [, decimals = ''] = text.split(/[.,]/);
  if (decimals.replace(/0+$/, '').length > 2) return { kind: 'error', reason: 'too_many_decimals' };
  const value = Number(text.replace(',', '.'));
  if (value < 0) return { kind: 'error', reason: 'negative' };
  if (max !== null && value > max) return { kind: 'error', reason: 'above_max' };
  return { kind: 'value', value };
}
