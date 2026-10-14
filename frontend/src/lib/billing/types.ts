/** Espejo de los DTO de cobros del backend (`billing`): `Entitlement`, `PlanCatalogService.PriceView` y `BillingDtos`. Instantes en ISO-8601, ids UUID como cadena. */
export type PlanKind = 'FREE' | 'TIERED' | 'COMMUNITY';
export type SubscriptionPeriod = 'MONTHLY' | 'ANNUAL';
export type SubscriptionSource = 'PAYPAL' | 'COUPON' | 'MANUAL';
export type SubscriptionStatus = 'PENDING' | 'ACTIVE' | 'PAST_DUE' | 'CANCELLED' | 'EXPIRED';

/** Lo que el plan vigente concede a la institución; sin suscripción vigente es FREE con `status` y `periodEnd` nulos. `maxUsers` nulo = ilimitado. */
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
}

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
}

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
}

/** `GET /api/public/plans`. */
export interface PublicPlans {
  plans: PriceView[];
  annualDiscountPct: number;
  salesContactUrl: string | null;
}
