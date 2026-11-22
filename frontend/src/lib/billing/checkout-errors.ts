import { isApiError } from '@/lib/api/problem';

/**
 * File: billing/checkout-errors.ts
 *
 * Clasificación de los fallos al iniciar un checkout de PayPal y su traducción a mensajes.
 */

/**
 * Type: PayPalCheckoutProblem
 *
 * Por qué falló iniciar un checkout de PayPal (`tenant/billing/checkout` o `…/packs/{code}/checkout`), sin texto: cada pantalla lo
 * traduce con sus mensajes (<checkoutMessage>). Misma clasificación que tenía `billing-view.tsx`.
 * - `prepaid`: plan de PagoPlux prepago con periodo por delante (409 `reason=PAGOPLUX_PREPAID`); PayPal lo retiraría y se perdería lo pagado.
 * - `blocked`: otro 409 / `BILLING_STATE` (p. ej. un cambio programado).
 * - `notConfigured`: PayPal no configurado (o un 503 que no es el servidor saturado `SERVICE_BUSY`, ADR-0129).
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
 * Clasifica un fallo al iniciar el checkout de PayPal: 409 con `reason=PAGOPLUX_PREPAID` a `prepaid`; `BILLING_STATE` u otro 409 a
 * `blocked`; 429 a `rateLimited`; `PAYPAL_NOT_CONFIGURED` o un 503 distinto de `SERVICE_BUSY` a `notConfigured`; `PAYPAL_ERROR` o 502 a
 * `paypalError`; el resto a `generic`.
 *
 * Parameters:
 *
 *    e                 - El error capturado.
 *    fallbackPeriodEnd - Fin del periodo vigente que conoce la pantalla, por si el 409 prepago no trae `periodEnd`.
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
 * Textos de cada caso, ya traducidos por quien llama (cada pantalla tiene su espacio de nombres).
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
 * El mensaje para la persona según <payPalCheckoutProblem>; `date` formatea el fin del prepago en su idioma.
 */
export function checkoutMessage(e: unknown, messages: CheckoutMessages, opts: { date: (iso: string) => string; fallbackPeriodEnd?: string | null }): string {
  const p = payPalCheckoutProblem(e, opts.fallbackPeriodEnd ?? null);
  return p.kind === 'prepaid' ? messages.prepaid(opts.date(p.periodEnd)) : messages[p.kind];
}
