/**
 * File: membership/money.ts
 *
 * Reading and writing the membership price in the offer field.
 */
const USD = /^(\d{1,4})(?:[.,](\d{1,2}))?$/;
/**
 * Constant: MAX_PRICE_CENTS
 *
 * Membership cap: 100000 cents (spec B §3).
 */
export const MAX_PRICE_CENTS = 100_000;

/**
 * Function: parseUsdToCents
 *
 * «15», «15.5» or «15,50» → cents; `null` if it is not a valid amount between 0 and 1000 USD. No floating point.
 */
export function parseUsdToCents(input: string): number | null {
  const m = USD.exec(input.trim());
  if (!m) return null;
  const cents = Number(m[1]) * 100 + Number((m[2] ?? '0').padEnd(2, '0'));
  return cents <= MAX_PRICE_CENTS ? cents : null;
}

/**
 * Function: centsToInput
 *
 * Cents → text of the price field («15.00»).
 */
export function centsToInput(cents: number): string {
  return `${Math.trunc(cents / 100)}.${String(cents % 100).padStart(2, '0')}`;
}
