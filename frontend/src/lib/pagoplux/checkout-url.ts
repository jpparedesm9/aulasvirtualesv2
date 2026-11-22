import type { PaymentPurpose } from './types';

/**
 * File: pagoplux/checkout-url.ts
 *
 * Building and validating the URLs of the `/pagar` payment page: safe return path, order id (`intent`) and full navigation.
 */

/**
 * Constant: ALLOWED_RETURN
 *
 * Internal routes that `/pagar` may return to (`return` parameter). EXACT route match, never by prefix: this way no
 * absolute URLs, `//host`, backslashes, `..` or encoded variants are valid.
 */
export const ALLOWED_RETURN = ['/admin/billing', '/profile/membership', '/unirse/retorno'] as const;

const RETORNO_QUERY = /^sub=[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Function: safeReturn
 *
 * The allowed route or `/`. The query is discarded except `/unirse/retorno?sub=<uuid>` (the return from the public sign-up); a fragment is
 * always discarded. `raw` is the value already decoded once (the one from `searchParams`): a remaining `%2F` matches nothing.
 *
 * Parameters:
 *
 *    raw - Value of the `return` parameter.
 *
 * Returns:
 *
 *    One of the <ALLOWED_RETURN> routes (with `?sub=<uuid>` only on `/unirse/retorno`) or `/`.
 */
export function safeReturn(raw: string | null | undefined): string {
  if (typeof raw !== 'string') return '/';
  const hash = raw.indexOf('#');
  const noHash = hash >= 0 ? raw.slice(0, hash) : raw;
  const q = noHash.indexOf('?');
  const path = q >= 0 ? noHash.slice(0, q) : noHash;
  const query = q >= 0 ? noHash.slice(q + 1) : '';
  if (!(ALLOWED_RETURN as readonly string[]).includes(path)) return '/';
  return path === '/unirse/retorno' && RETORNO_QUERY.test(query) ? `${path}?${query}` : path;
}

/**
 * Function: checkoutUrl
 *
 * Relative URL of the payment page, with the same form as the backend's `payUrl`
 * (`/pagar?purpose=MEMBERSHIP&ref=<id>&return=<encoded route>`). `returnTo` goes through <safeReturn> first.
 */
export function checkoutUrl(purpose: PaymentPurpose, ref: string, returnTo: string): string {
  return `/pagar?purpose=${purpose}&ref=${encodeURIComponent(ref)}&return=${encodeURIComponent(safeReturn(returnTo))}`;
}

const INTENT_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Function: isIntentId
 *
 * A payment order id in UUID form: the only thing `/pagar` admits in its `intent` parameter.
 */
export function isIntentId(v: unknown): v is string {
  return typeof v === 'string' && INTENT_ID.test(v);
}

/**
 * Function: withIntent
 *
 * `href` with the `intent` parameter set to the order id (or removed with `null`), keeping the route and the other parameters. Only the order's
 * UUID: a value without that form does not enter the URL (the payer's data never travels in it). Returns route + query.
 */
export function withIntent(href: string, intentId: string | null): string {
  const url = new URL(href);
  if (intentId !== null && isIntentId(intentId)) url.searchParams.set('intent', intentId);
  else url.searchParams.delete('intent');
  return `${url.pathname}${url.search}`;
}

/**
 * Function: goToCheckout
 *
 * FULL navigation to the payment page (never `router.push`): the CSP is set per document and only `/pagar`'s admits the Paybox.
 * It only accepts relative URLs that start with `/pagar?` (the backend's or <checkoutUrl>'s).
 *
 * Throws:
 *
 *    Error - If the URL does not start with `/pagar?`.
 */
export function goToCheckout(url: string): void {
  if (!url.startsWith('/pagar?')) throw new Error('checkoutUrl');
  window.location.assign(url);
}
