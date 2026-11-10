/** Espejo de los DTO de cobros del backend (`billing`): `Entitlement`, `PlanCatalogService.PriceView` y `BillingDtos`. Instantes en ISO-8601, ids UUID como cadena. */
export type PlanKind = 'FREE' | 'TIERED' | 'COMMUNITY';
export type SubscriptionPeriod = 'MONTHLY' | 'ANNUAL';
export type SubscriptionSource = 'PAYPAL' | 'COUPON' | 'MANUAL';
export type SubscriptionStatus = 'PENDING' | 'ACTIVE' | 'PAST_DUE' | 'CANCELLED' | 'EXPIRED';

/** Un cupo mensual (ADR-0101): `limit` nulo = sin límite; `used` incluye lo cubierto por paquetes (`fromCredits`); `credits` = saldo de paquetes. */
export interface Quota { limit: number | null; used: number; fromCredits: number; credits: number }
/** Lo que queda del cupo del plan más los créditos; `Infinity` sin límite. */
export function quotaRemaining(q: Quota): number {
  if (q.limit === null) return Infinity;
  return Math.max(0, q.limit - (q.used - q.fromCredits)) + q.credits;
}
export function quotaExhausted(q: Quota): boolean { return q.limit !== null && quotaRemaining(q) <= 0; }
export interface Quotas { aiCalls: Quota; meetingMinutes: Quota; recordingMinutes: Quota; transcriptionMinutes: Quota }
export type CreditKind = 'AI' | 'MEETING' | 'RECORDING';

/**
 * Lo que el plan vigente concede a la institución; sin suscripción vigente es FREE con `status` y `periodEnd` nulos. `maxUsers` nulo = ilimitado
 * (usuarios activos al mes). `exempt`: todo sin límite y sin suscripción (ADR-0103). `quotasEnforced`: los cupos cortan de verdad o solo se miden.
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

/** Precio y cupos de un plan (cupos nulos = sin límite). */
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

/** Paquete comprable: unidades del tipo principal y, si la hay, bonificación. Mismo precio en todos los planes; no caduca. */
export interface PackView { code: string; name: string; kind: CreditKind; units: number; bonusKind: CreditKind | null; bonusUnits: number | null; priceCents: number; active: boolean; sortOrder: number }
export interface CreditView { id: string; kind: CreditKind; units: number; source: 'PAYPAL_ORDER' | 'MANUAL'; reference: string | null; note: string | null; createdAt: string }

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
}

export type PaymentStatus = 'COMPLETED' | 'REFUNDED';

export interface PaymentView {
  id: string;
  amountCents: number;
  status: PaymentStatus;
  paidAt: string;
  planCode: string | null;
}

/** `GET /api/tenant/billing` y la respuesta de return/cancel/coupon. */
export interface BillingOverview {
  entitlement: Entitlement;
  current: SubscriptionView | null;
  /** Cambio ya aprobado en PayPal que empieza más adelante (siempre ACTIVE). */
  scheduled: SubscriptionView | null;
  /** Checkout de PayPal abierto más reciente (PENDING, aún sin aprobar), empiece ya o al terminar el plan vigente. */
  pending: SubscriptionView | null;
  plans: PriceView[];
  annualDiscountPct: number;
  salesContactUrl: string | null;
  payments: PaymentView[];
  paypalConfigured: boolean;
  annualFreeMonths: number;
  packs: PackView[];
  credits: CreditView[];
}

/**
 * `GET /api/tenant/billing/checkout/preview`: lo que supondrá el checkout del plan, con el mismo cálculo que fija el inicio del cobro en
 * PayPal. En una subida, `creditCents` es lo que queda del plan vigente descontado en días (0 si se cobra ahora).
 */
export interface ChangePreview {
  upgrade: boolean;
  creditCents: number;
  /** Primer cobro en PayPal: ahora en una subida sin crédito; fin del periodo vigente si no es subida. */
  firstChargeAt: string;
}

/** `GET /api/public/plans`. */
export interface PublicPlans {
  plans: PriceView[];
  annualDiscountPct: number;
  annualFreeMonths: number;
  salesContactUrl: string | null;
  packs: PackView[];
}
