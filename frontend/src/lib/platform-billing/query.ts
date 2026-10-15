/** Filas por página de las listas del portal de cobros (el backend topa `size` en 200). */
export const PAGE_SIZE = 50;

/** Querystring sin los valores vacíos (el backend trata «sin parámetro» como «sin filtro»). Módulo puro: lo usan también las páginas de servidor. */
export function qs(params: object): string {
  const sp = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== null && v !== '') sp.set(k, String(v));
  const s = sp.toString();
  return s ? `?${s}` : '';
}

/** Página máxima que se pide (el backend la acota igual: más allá desbordaría el `int` del OFFSET). */
export const MAX_PAGE = 1_000_000;

/** Página 0-based de un parámetro de URL (cualquier valor no entero o negativo es la primera; el tope es {@link MAX_PAGE}). */
export function pageOf(raw: string | undefined): number {
  const n = Number(raw);
  return Number.isInteger(n) && n > 0 ? Math.min(n, MAX_PAGE) : 0;
}

/** Estados por los que filtra el backend; `FREE` = instituciones sin suscripción de pago. */
export const SUBSCRIPTION_STATUS_FILTERS = ['FREE', 'ACTIVE', 'PAST_DUE', 'PENDING'] as const;
