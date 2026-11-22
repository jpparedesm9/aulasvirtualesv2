import type { PackView, PriceView, SubscriptionPeriod } from './types';

/**
 * File: billing/checkout-options.ts
 *
 * Tipos de las opciones de checkout (`GET /api/tenant/billing/checkout/options`) y la ruta para pedirlas.
 */

/**
 * Type: CheckoutProvider
 *
 * Medio de pago del checkout.
 */
export type CheckoutProvider = 'PAGOPLUX' | 'PAYPAL';

/**
 * Type: CheckoutMethodReason
 *
 * Por qué un medio no está disponible para este producto (las mismas funciones que rechazan al pagar, spec §5.2):
 * PagoPlux ⇒ `PAYPAL_ACTIVE` | `PAGOPLUX_OTHER_PLAN`; PayPal ⇒ `PAGOPLUX_PREPAID` (con `periodEnd`) | `SCHEDULED_CHANGE`.
 */
export type CheckoutMethodReason = 'PAYPAL_ACTIVE' | 'PAGOPLUX_OTHER_PLAN' | 'PAGOPLUX_PREPAID' | 'SCHEDULED_CHANGE';

/**
 * Interface: CheckoutMethod
 *
 * Un medio configurado en la plataforma; los no configurados no se listan. PagoPlux va primero.
 */
export interface CheckoutMethod {
  provider: CheckoutProvider;
  available: boolean;
  /** Solo si no está disponible; un motivo que esta versión no conoce se muestra con un texto genérico. */
  reason: CheckoutMethodReason | (string & {}) | null;
  /** Con `PAGOPLUX_PREPAID`: fin del periodo prepago (ISO-8601). */
  periodEnd: string | null;
}

/**
 * Interface: CheckoutOptions
 *
 * `GET /api/tenant/billing/checkout/options?purpose=PLAN|PACK&ref=…` (`billing:manage`, backend `BillingDtos.CheckoutOptions`). Solo
 * lectura: el importe que se cobra lo vuelve a fijar el servidor al crear el pedido o la orden.
 */
export interface CheckoutOptions {
  purpose: 'PLAN' | 'PACK';
  /** Referencia canónica (código del paquete en mayúsculas, `<plan>:<periodo>`). */
  ref: string;
  title: string;
  amountCents: number;
  currency: 'USD';
  /** Modo de impuesto `BASE12` de PagoPlux: el total lleva «IVA incluido». */
  taxIncluded: boolean;
  pack: PackView | null;
  plan: PriceView | null;
  period: SubscriptionPeriod | null;
  methods: CheckoutMethod[];
}

/**
 * Type: CheckoutRecurrence
 *
 * Recurrencia de la compra (spec §5.2). La vista la pone en palabras según el medio: un plan con PayPal es una suscripción que se renueva;
 * con PagoPlux, un prepago de un mes o un año que no se renueva solo.
 */
export type CheckoutRecurrence = 'ONE_TIME' | 'PREPAID_MONTH' | 'PREPAID_YEAR' | 'MEMBERSHIP';

/**
 * Interface: CheckoutSummary
 *
 * Resumen del checkout que arma el servidor de `/pagar`: nombre real, lo que incluye (ya traducido), total y recurrencia. Informativo.
 */
export interface CheckoutSummary { title: string; lines: string[]; amountCents: number; taxIncluded: boolean; recurrence: CheckoutRecurrence }

/**
 * Function: checkoutOptionsPath
 *
 * Ruta de las opciones de checkout de un plan o paquete (`ref` va codificada en la URL).
 */
export function checkoutOptionsPath(purpose: 'PLAN' | 'PACK', ref: string): string {
  return `/api/tenant/billing/checkout/options?purpose=${purpose}&ref=${encodeURIComponent(ref)}`;
}
