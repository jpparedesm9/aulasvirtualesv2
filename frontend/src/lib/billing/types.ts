/**
 * File: billing/types.ts
 *
 * Mirror of the backend billing DTOs (`billing`): `Entitlement`, `PlanCatalogService.PriceView` and `BillingDtos`. Instants in ISO-8601,
 * UUID ids as strings.
 */

/**
 * Type: PlanKind
 *
 * Kind of plan of the institution.
 */
export type PlanKind = 'FREE' | 'TIERED' | 'COMMUNITY';
export type SubscriptionPeriod = 'MONTHLY' | 'ANNUAL';
/**
 * Type: SubscriptionSource
 *
 * Origin of a subscription. `PAGOPLUX`: prepaid plan for one period (paid again when it ends); it does not renew on its own like PayPal's.
 */
export type SubscriptionSource = 'PAYPAL' | 'COUPON' | 'MANUAL' | 'PAGOPLUX';
export type SubscriptionStatus = 'PENDING' | 'ACTIVE' | 'PAST_DUE' | 'CANCELLED' | 'EXPIRED';
/**
 * Type: CancelOrigin
 *
 * Who originated the cancellation (backend `CancelOrigin`).
 */
export type CancelOrigin = 'SELF' | 'ADMIN' | 'USER_SUSPENDED' | 'TENANT_SUSPENDED' | 'PAYPAL' | 'PLATFORM';
/**
 * Constant: PLAN_CANCEL_REASONS
 *
 * Cancellation reasons offered by «Plan y uso» (backend `CancelReason.plan`).
 */
export const PLAN_CANCEL_REASONS = ['PRICE', 'NOT_USING', 'MISSING_FEATURE', 'SWITCHING', 'OTHER'] as const;
export type PlanCancelReasonCode = (typeof PLAN_CANCEL_REASONS)[number];
/**
 * Interface: PlanCancelBody
 *
 * Optional body of `POST tenant/billing/cancel`: everything is optional and never blocks the cancellation.
 */
export interface PlanCancelBody { reasonCode?: PlanCancelReasonCode; reasonText?: string }

/**
 * Interface: Quota
 *
 * A monthly quota (ADR-0101): `limit` null = unlimited; `used` includes what packages covered (`fromCredits`); `credits` = package balance.
 */
export interface Quota { limit: number | null; used: number; fromCredits: number; credits: number }
/**
 * Function: quotaRemaining
 *
 * What is left of the plan quota plus the credits; `Infinity` without a limit. What was used and already covered by packages (`fromCredits`) does not spend
 * the plan quota, and it never goes below zero before adding the credits.
 */
export function quotaRemaining(q: Quota): number {
  if (q.limit === null) return Infinity;
  return Math.max(0, q.limit - (q.used - q.fromCredits)) + q.credits;
}
/**
 * Function: quotaExhausted
 *
 * True if the quota has a limit and <quotaRemaining> reached zero.
 */
export function quotaExhausted(q: Quota): boolean { return q.limit !== null && quotaRemaining(q) <= 0; }
export interface Quotas { aiCalls: Quota; meetingMinutes: Quota; recordingMinutes: Quota; transcriptionMinutes: Quota }
export type CreditKind = 'AI' | 'MEETING' | 'RECORDING';

/**
 * Interface: Entitlement
 *
 * What the current plan grants the institution; without a current subscription it is FREE with `status` and `periodEnd` null. `maxUsers` null = unlimited
 * (active users per month). `exempt`: everything unlimited and no subscription (ADR-0103). `quotasEnforced`: quotas actually cut off or are only measured.
 */
export interface Entitlement {
  planCode: string;
  kind: PlanKind;
  maxUsers: number | null;
  usedUsers: number;
  aiEnabled: boolean;
  sellingEnabled: boolean;
  status: SubscriptionStatus | null;
  periodEnd: string | null;
  cancelAtPeriodEnd: boolean;
  exempt: boolean;
  quotas: Quotas;
  videoBytesLimit: number | null;
  commissionPct: number;
  quotasEnforced: boolean;
}

/**
 * Interface: PriceView
 *
 * Price and quotas of a plan (null quotas = unlimited).
 */
export interface PriceView {
  code: string;
  name: string;
  kind: PlanKind;
  maxUsers: number | null;
  monthlyPriceCents: number;
  annualPriceCents: number;
  annualAllowed: boolean;
  active: boolean;
  description: string | null;
  aiCallsMonth: number | null;
  meetingMinutesMonth: number | null;
  recordingMinutesMonth: number | null;
  transcriptionMinutesMonth: number | null;
  videoGb: number | null;
  commissionPct: number;
  customDomain: boolean;
}

/**
 * Interface: PackView
 *
 * Purchasable package: units of the main kind and, if there is one, a bonus. Same price on all plans; it does not expire.
 */
export interface PackView { code: string; name: string; kind: CreditKind; units: number; bonusKind: CreditKind | null; bonusUnits: number | null; priceCents: number; active: boolean; sortOrder: number }
export interface CreditView { id: string; kind: CreditKind; units: number; source: 'PAYPAL_ORDER' | 'MANUAL' | 'PAGOPLUX'; reference: string | null; note: string | null; createdAt: string }

export interface SubscriptionView {
  id: string;
  planCode: string | null;
  planName: string | null;
  period: SubscriptionPeriod;
  source: SubscriptionSource;
  status: SubscriptionStatus;
  effectiveFrom: string;
  currentPeriodStart: string | null;
  currentPeriodEnd: string | null;
  cancelAtPeriodEnd: boolean;
  /** Cancellation data (null if not requested or if it was marked before being recorded). */
  cancelRequestedAt: string | null;
  cancelOrigin: CancelOrigin | null;
  cancelReasonCode: string | null;
  cancelReasonText: string | null;
}

export type PaymentStatus = 'COMPLETED' | 'REFUNDED';

export interface PaymentView {
  id: string;
  amountCents: number;
  status: PaymentStatus;
  paidAt: string;
  planCode: string | null;
}

/**
 * Interface: BillingOverview
 *
 * `GET /api/tenant/billing` and the return/cancel/coupon response.
 */
export interface BillingOverview {
  entitlement: Entitlement;
  current: SubscriptionView | null;
  /** Change already approved in PayPal that starts later (always ACTIVE). */
  scheduled: SubscriptionView | null;
  /** Most recent open PayPal checkout (PENDING, not yet approved), whether it starts now or when the current plan ends. */
  pending: SubscriptionView | null;
  plans: PriceView[];
  annualDiscountPct: number;
  salesContactUrl: string | null;
  payments: PaymentView[];
  paypalConfigured: boolean;
  annualFreeMonths: number;
  packs: PackView[];
  credits: CreditView[];
  /** «Mantener mi plan» is available: the current plan is cancelled and can still continue. */
  keepAvailable: boolean;
  /** PagoPlux is active on the platform: plans and packages can also be paid at `/pagar` (together with `paypalConfigured` it decides which methods are offered). */
  pagoPluxEnabled: boolean;
}

/**
 * Interface: ChangePreview
 *
 * `GET /api/tenant/billing/checkout/preview`: what the plan's checkout will entail, with the same calculation that sets the start of the charge in
 * PayPal. On an upgrade, `creditCents` is what remains of the current plan, prorated by days (0 if charged now).
 */
export interface ChangePreview {
  upgrade: boolean;
  creditCents: number;
  /** First charge in PayPal: now on an upgrade without credit; end of the current period if it is not an upgrade. */
  firstChargeAt: string;
}

/**
 * Interface: PublicPlans
 *
 * `GET /api/public/plans`.
 */
export interface PublicPlans {
  plans: PriceView[];
  annualDiscountPct: number;
  annualFreeMonths: number;
  salesContactUrl: string | null;
  packs: PackView[];
}
