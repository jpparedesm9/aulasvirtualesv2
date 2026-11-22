/**
 * File: billing/money.ts
 *
 * Conversion between cents and dollars to display and read amounts.
 */

/**
 * Function: formatUsd
 *
 * Cents → USD currency in the person's language (always two decimals).
 */
export function formatUsd(cents: number, locale: string): string {
  return new Intl.NumberFormat(locale, { style: 'currency', currency: 'USD', minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(cents / 100);
}

/**
 * Function: monthlyEquivalent
 *
 * What an annual plan costs per month (to display «equivale a X/mes»).
 */
export function monthlyEquivalent(annualCents: number): number {
  return Math.round(annualCents / 12);
}

/**
 * Function: parseUsdToCents
 *
 * Dollar amount typed by a person (with optional sign, point or comma, up to two decimals) → whole cents, without going through
 * floating point. `null` if it is not a valid amount (up to 9 integer digits).
 */
export function parseUsdToCents(input: string): number | null {
  const m = /^([+-])?(\d{1,9})(?:[.,](\d{1,2}))?$/.exec(input.trim());
  if (!m) return null;
  const cents = Number(m[2]) * 100 + Number((m[3] ?? '').padEnd(2, '0'));
  return m[1] === '-' ? -cents : cents;
}
