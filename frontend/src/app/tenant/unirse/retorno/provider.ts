/** Medio con el que se pagó el alta, para la copia de la página de retorno (la respuesta de `/return` no dice la fuente de la fila). */
export type ReturnProvider = 'PAYPAL' | 'PAGOPLUX';

/** Parámetros que PayPal añade a la `return_url` de la suscripción al volver de aprobarla. */
const PAYPAL_PARAMS = ['subscription_id', 'ba_token', 'token'] as const;

/**
 * Quién devuelve a la persona a `/unirse/retorno?sub=<id>`: PayPal (con sus parámetros además de `sub`) o `/pagar` de PagoPlux (solo `sub`).
 * Es una pista para la redacción de los avisos; el sondeo y el resultado no dependen de ella.
 */
export function returnProvider(params: Record<string, string | string[] | undefined>): ReturnProvider {
  const present = (v: string | string[] | undefined) => (Array.isArray(v) ? v.some((x) => x !== '') : v !== undefined && v !== '');
  return PAYPAL_PARAMS.some((k) => present(params[k])) ? 'PAYPAL' : 'PAGOPLUX';
}
