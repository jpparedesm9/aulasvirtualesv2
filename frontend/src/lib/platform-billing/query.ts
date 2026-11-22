/**
 * File: platform-billing/query.ts
 *
 * Paginación y querystring de las listas del portal de cobros de plataforma. Módulo puro: lo usan también las páginas de servidor.
 */

/**
 * Constant: PAGE_SIZE
 *
 * Filas por página de las listas del portal de cobros (el backend topa `size` en 200).
 */
export const PAGE_SIZE = 50;

/**
 * Function: qs
 *
 * Querystring sin los valores vacíos (el backend trata «sin parámetro» como «sin filtro»); devuelve `''` si no queda ninguno.
 */
export function qs(params: object): string {
  const sp = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== null && v !== '') sp.set(k, String(v));
  const s = sp.toString();
  return s ? `?${s}` : '';
}

/**
 * Constant: MAX_PAGE
 *
 * Página máxima que se pide (el backend la acota igual: más allá desbordaría el `int` del OFFSET).
 */
export const MAX_PAGE = 1_000_000;

/**
 * Function: pageOf
 *
 * Página 0-based de un parámetro de URL (cualquier valor no entero o negativo es la primera; el tope es <MAX_PAGE>).
 */
export function pageOf(raw: string | undefined): number {
  const n = Number(raw);
  return Number.isInteger(n) && n > 0 ? Math.min(n, MAX_PAGE) : 0;
}

/**
 * Constant: SUBSCRIPTION_STATUS_FILTERS
 *
 * Estados por los que filtra el backend; `FREE` = instituciones sin suscripción de pago.
 */
export const SUBSCRIPTION_STATUS_FILTERS = ['FREE', 'ACTIVE', 'PAST_DUE', 'PENDING'] as const;
