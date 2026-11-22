import type { BillingSubscriptionStatus } from '@/lib/api/types';

/**
 * File: platform-billing/format.ts
 *
 * Conversion and reading of amounts, integers and dates in the forms of the platform billing portal.
 */

/**
 * Constant: MAX_PRICE_USD
 *
 * Maximum price the backend accepts (`@Max(100_000_000)` cents).
 */
export const MAX_PRICE_USD = 1_000_000;

/**
 * Function: usdToCents
 *
 * USD amount typed by the person → cents. Accepts «25», «25.5», «25,50»; returns `null` if it is not a valid amount
 * (negative, more than two decimals, text or above <MAX_PRICE_USD>).
 */
export function usdToCents(text: string): number | null {
  const s = text.trim().replace(',', '.');
  if (!/^\d{1,7}(\.\d{1,2})?$/.test(s)) return null;
  const cents = Math.round(Number(s) * 100);
  return cents <= MAX_PRICE_USD * 100 ? cents : null;
}

/**
 * Function: centsToUsd
 *
 * Cents → text for the amount field («2500» → «25.00»).
 */
export function centsToUsd(cents: number): string {
  return (cents / 100).toFixed(2);
}

/**
 * Function: parseInteger
 *
 * Integer ≥ `min` in a text field; `null` if it is empty, not an integer or exceeds 9 digits.
 */
export function parseInteger(text: string, min = 0): number | null {
  const s = text.trim();
  if (!/^\d{1,9}$/.test(s)) return null;
  const n = Number(s);
  return n >= min ? n : null;
}

/**
 * Constant: STATUS_TONE
 *
 * Visual tone of each subscription status.
 */
export const STATUS_TONE: Record<BillingSubscriptionStatus, 'success' | 'warning' | 'danger' | 'neutral' | 'info'> = {
  ACTIVE: 'success', PAST_DUE: 'danger', PENDING: 'warning', CANCELLED: 'neutral', EXPIRED: 'neutral',
};

/**
 * Function: dateToIso
 *
 * `YYYY-MM-DD` (date field) → UTC instant at midnight; with `endOfDay` that of the next day (the backend uses `paid_at < to`). Returns `undefined` if the text is not a valid date.
 */
export function dateToIso(date: string, endOfDay = false): string | undefined {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) return undefined;
  const d = new Date(`${date}T00:00:00.000Z`);
  if (Number.isNaN(d.getTime())) return undefined;
  if (endOfDay) d.setUTCDate(d.getUTCDate() + 1);
  return d.toISOString();
}
