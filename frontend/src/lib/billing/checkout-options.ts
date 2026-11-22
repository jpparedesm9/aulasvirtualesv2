import type { PackView, PriceView, SubscriptionPeriod } from './types';

/**
 * File: billing/checkout-options.ts
 *
 * Types of the checkout options (`GET /api/tenant/billing/checkout/options`) and the route to request them.
 */

/**
 * Type: CheckoutProvider
 *
 * Checkout payment method.
 */
export type CheckoutProvider = 'PAGOPLUX' | 'PAYPAL';

/**
 * Type: CheckoutMethodReason
 *
 * Why a method is not available for this product (the same functions that reject at payment time, spec §5.2):
 * PagoPlux ⇒ `PAYPAL_ACTIVE` | `PAGOPLUX_OTHER_PLAN`; PayPal ⇒ `PAGOPLUX_PREPAID` (with `periodEnd`) | `SCHEDULED_CHANGE`.
 */
export type CheckoutMethodReason = 'PAYPAL_ACTIVE' | 'PAGOPLUX_OTHER_PLAN' | 'PAGOPLUX_PREPAID' | 'SCHEDULED_CHANGE';

/**
 * Interface: CheckoutMethod
 *
 * A method configured on the platform; unconfigured ones are not listed. PagoPlux goes first.
 */
export interface CheckoutMethod {
  provider: CheckoutProvider;
  available: boolean;
  /** Only if not available; a reason that this version does not know is shown with a generic text. */
  reason: CheckoutMethodReason | (string & {}) | null;
  /** With `PAGOPLUX_PREPAID`: end of the prepaid period (ISO-8601). */
  periodEnd: string | null;
}

/**
 * Interface: CheckoutOptions
 *
 * `GET /api/tenant/billing/checkout/options?purpose=PLAN|PACK&ref=…` (`billing:manage`, backend `BillingDtos.CheckoutOptions`). Read-only:
 * the amount charged is set again by the server when creating the order or the order.
 */
export interface CheckoutOptions {
  purpose: 'PLAN' | 'PACK';
  /** Canonical reference (package code in uppercase, `<plan>:<period>`). */
  ref: string;
  title: string;
  amountCents: number;
  currency: 'USD';
  /** PagoPlux `BASE12` tax mode: the total carries «IVA incluido». */
  taxIncluded: boolean;
  pack: PackView | null;
  plan: PriceView | null;
  period: SubscriptionPeriod | null;
  methods: CheckoutMethod[];
}

/**
 * Type: CheckoutRecurrence
 *
 * Recurrence of the purchase (spec §5.2). The view puts it into words according to the method: a plan with PayPal is a subscription that renews;
 * with PagoPlux, a one-month or one-year prepayment that does not renew on its own.
 */
export type CheckoutRecurrence = 'ONE_TIME' | 'PREPAID_MONTH' | 'PREPAID_YEAR' | 'MEMBERSHIP';

/**
 * Interface: CheckoutSummary
 *
 * Checkout summary built by the `/pagar` server: real name, what it includes (already translated), total and recurrence. Informational.
 */
export interface CheckoutSummary { title: string; lines: string[]; amountCents: number; taxIncluded: boolean; recurrence: CheckoutRecurrence }

/**
 * Function: checkoutOptionsPath
 *
 * Route of the checkout options of a plan or package (`ref` is encoded in the URL).
 */
export function checkoutOptionsPath(purpose: 'PLAN' | 'PACK', ref: string): string {
  return `/api/tenant/billing/checkout/options?purpose=${purpose}&ref=${encodeURIComponent(ref)}`;
}
