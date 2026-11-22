import type { PaymentPurpose } from './types';

/**
 * File: pagoplux/checkout-url.ts
 *
 * Construcción y validación de las URL de la página de pago `/pagar`: ruta de retorno segura, id de pedido (`intent`) y navegación completa.
 */

/**
 * Constant: ALLOWED_RETURN
 *
 * Rutas internas a las que `/pagar` puede volver (parámetro `return`). Coincidencia EXACTA de la ruta, nunca por prefijo: así no hay
 * URL absolutas, `//host`, barras invertidas, `..` ni variantes codificadas que valgan.
 */
export const ALLOWED_RETURN = ['/admin/billing', '/profile/membership', '/unirse/retorno'] as const;

const RETORNO_QUERY = /^sub=[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Function: safeReturn
 *
 * La ruta permitida o `/`. La consulta se descarta salvo `/unirse/retorno?sub=<uuid>` (el regreso del alta pública); un fragmento se
 * descarta siempre. `raw` es el valor ya decodificado una vez (el de `searchParams`): un `%2F` restante no coincide con nada.
 *
 * Parameters:
 *
 *    raw - Valor del parámetro `return`.
 *
 * Returns:
 *
 *    Una de las rutas de <ALLOWED_RETURN> (con `?sub=<uuid>` solo en `/unirse/retorno`) o `/`.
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
 * URL relativa de la página de pago, con la misma forma que la `payUrl` del backend
 * (`/pagar?purpose=MEMBERSHIP&ref=<id>&return=<ruta codificada>`). `returnTo` pasa antes por <safeReturn>.
 */
export function checkoutUrl(purpose: PaymentPurpose, ref: string, returnTo: string): string {
  return `/pagar?purpose=${purpose}&ref=${encodeURIComponent(ref)}&return=${encodeURIComponent(safeReturn(returnTo))}`;
}

const INTENT_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Function: isIntentId
 *
 * Un id de pedido de pago con forma de UUID: lo único que `/pagar` admite en su parámetro `intent`.
 */
export function isIntentId(v: unknown): v is string {
  return typeof v === 'string' && INTENT_ID.test(v);
}

/**
 * Function: withIntent
 *
 * `href` con el parámetro `intent` fijado al id del pedido (o quitado con `null`), conservando la ruta y el resto de parámetros. Solo el
 * UUID del pedido: un valor sin esa forma no entra en la URL (los datos del pagador nunca viajan en ella). Devuelve ruta + consulta.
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
 * Navegación COMPLETA a la página de pago (nunca `router.push`): la CSP se fija por documento y solo la de `/pagar` admite el Paybox.
 * Solo acepta URL relativas que empiezan por `/pagar?` (la del backend o la de <checkoutUrl>).
 *
 * Throws:
 *
 *    Error - Si la URL no empieza por `/pagar?`.
 */
export function goToCheckout(url: string): void {
  if (!url.startsWith('/pagar?')) throw new Error('checkoutUrl');
  window.location.assign(url);
}
