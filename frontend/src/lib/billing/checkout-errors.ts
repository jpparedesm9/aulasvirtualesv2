import { isApiError } from '@/lib/api/problem';

/**
 * File: billing/checkout-errors.ts
 *
 * Classification of failures when starting a PayPal checkout and their translation into messages.
 */

/**
 * Type: PayPalCheckoutProblem
 *
 * Why starting a PayPal checkout failed (`tenant/billing/checkout` or `…/packs/{code}/checkout`), without text: each screen
 * translates it with its own messages (<checkoutMessage>). Same classification that `billing-view.tsx` had.
 * - `prepaid`: PagoPlux prepaid plan with a period ahead (409 `reason=PAGOPLUX_PREPAID`); PayPal would withdraw it and what was paid would be lost.
 * - `blocked`: another 409 / `BILLING_STATE` (e.g. a scheduled change).
 * - `notConfigured`: PayPal not configured (or a 503 that is not the saturated server `SERVICE_BUSY`, ADR-0129).
 */
export type PayPalCheckoutProblem =
  | { kind: 'prepaid'; periodEnd: string }
  | { kind: 'blocked' }
  | { kind: 'rateLimited' }
  | { kind: 'notConfigured' }
  | { kind: 'paypalError' }
  | { kind: 'generic' };

/**
 * Function: payPalCheckoutProblem
 *
 * Classifies a failure when starting the PayPal checkout: 409 with `reason=PAGOPLUX_PREPAID` to `prepaid`; `BILLING_STATE` or another 409 to
 * `blocked`; 429 to `rateLimited`; `PAYPAL_NOT_CONFIGURED` or a 503 other than `SERVICE_BUSY` to `notConfigured`; `PAYPAL_ERROR` or 502 to
 * `paypalError`; the rest to `generic`.
 *
 * Parameters:
 *
 *    e                 - The caught error.
 *    fallbackPeriodEnd - End of the current period known to the screen, in case the prepaid 409 carries no `periodEnd`.
 */
export function payPalCheckoutProblem(e: unknown, fallbackPeriodEnd: string | null = null): PayPalCheckoutProblem {
  if (!isApiError(e)) return { kind: 'generic' };
  const reportedEnd = typeof e.problem?.periodEnd === 'string' ? e.problem.periodEnd : null;
  const prepaidEnd = e.status === 409 && e.problem?.reason === 'PAGOPLUX_PREPAID' ? reportedEnd ?? fallbackPeriodEnd : null;
  if (prepaidEnd) return { kind: 'prepaid', periodEnd: prepaidEnd };
  if (e.code === 'BILLING_STATE' || e.status === 409) return { kind: 'blocked' };
  if (e.code === 'RATE_LIMITED' || e.status === 429) return { kind: 'rateLimited' };
  if (e.code === 'PAYPAL_NOT_CONFIGURED' || (e.status === 503 && e.code !== 'SERVICE_BUSY')) return { kind: 'notConfigured' };
  if (e.code === 'PAYPAL_ERROR' || e.status === 502) return { kind: 'paypalError' };
  return { kind: 'generic' };
}

/**
 * Interface: CheckoutMessages
 *
 * Texts for each case, already translated by the caller (each screen has its own namespace).
 */
export interface CheckoutMessages {
  prepaid: (date: string) => string;
  blocked: string;
  rateLimited: string;
  notConfigured: string;
  paypalError: string;
  generic: string;
}

/**
 * Function: checkoutMessage
 *
 * The message for the person according to <payPalCheckoutProblem>; `date` formats the end of the prepaid period in their language.
 */
export function checkoutMessage(e: unknown, messages: CheckoutMessages, opts: { date: (iso: string) => string; fallbackPeriodEnd?: string | null }): string {
  const p = payPalCheckoutProblem(e, opts.fallbackPeriodEnd ?? null);
  return p.kind === 'prepaid' ? messages.prepaid(opts.date(p.periodEnd)) : messages[p.kind];
}
