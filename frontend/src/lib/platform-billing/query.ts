/**
 * File: platform-billing/query.ts
 *
 * Pagination and querystring of the platform billing portal lists. Pure module: the server pages use it too.
 */

/**
 * Constant: PAGE_SIZE
 *
 * Rows per page of the billing portal lists (the backend caps `size` at 200).
 */
export const PAGE_SIZE = 50;

/**
 * Function: qs
 *
 * Querystring without empty values (the backend treats «no parameter» as «no filter»); returns `''` if none remain.
 */
export function qs(params: object): string {
  const sp = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== null && v !== '') sp.set(k, String(v));
  const s = sp.toString();
  return s ? `?${s}` : '';
}

/**
 * Constant: MAX_PAGE
 *
 * Maximum page requested (the backend bounds it the same way: beyond it would overflow the OFFSET `int`).
 */
export const MAX_PAGE = 1_000_000;

/**
 * Function: pageOf
 *
 * 0-based page from a URL parameter (any non-integer or negative value is the first; the cap is <MAX_PAGE>).
 */
export function pageOf(raw: string | undefined): number {
  const n = Number(raw);
  return Number.isInteger(n) && n > 0 ? Math.min(n, MAX_PAGE) : 0;
}

/**
 * Constant: SUBSCRIPTION_STATUS_FILTERS
 *
 * Statuses the backend filters by; `FREE` = institutions without a paid subscription.
 */
export const SUBSCRIPTION_STATUS_FILTERS = ['FREE', 'ACTIVE', 'PAST_DUE', 'PENDING'] as const;
