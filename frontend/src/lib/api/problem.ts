import type { Problem } from '@/lib/tenant/types';

/**
 * Class: ApiError
 *
 * Error de una respuesta no exitosa del backend o del BFF. `code` es el código de dominio (`HTTP_<status>` si no hay cuerpo problem+json),
 * `fieldErrors` mapea campo → mensaje y `problem` conserva el cuerpo original (<Problem>) con datos específicos del código.
 */
export class ApiError extends Error {
  constructor(public readonly status: number, public readonly code: string, detail: string, public readonly fieldErrors: Record<string, string> = {}, public readonly problem?: Problem) {
    super(detail);
    this.name = 'ApiError';
  }
}

/**
 * Function: isApiError
 *
 * Type guard de <ApiError>.
 */
export function isApiError(e: unknown): e is ApiError { return e instanceof ApiError; }

/**
 * Constant: TOKEN_PATH
 *
 * Extrae la ruta del token y el motivo del detalle de un `THEME_INVALID`: "…: color.accent.default: color hex #RRGGBB" → ["color.accent.default", "color hex #RRGGBB"]
 */
const TOKEN_PATH = /([a-z]+(?:\.[A-Za-z0-9]+)+): ([^:]+)$/;

/**
 * Function: parseProblem
 *
 * Convierte una respuesta no exitosa en <ApiError>. Sin `content-type` JSON, `code` es `HTTP_<status>` y el detalle es el texto.
 * Con JSON: `errors[]` → `fieldErrors`; en un `THEME_INVALID` también se deriva un `fieldErrors[ruta]` del detalle; un 429 sin
 * `retryAfterSeconds` en el cuerpo lo toma de la cabecera `Retry-After`.
 *
 * Parameters:
 *
 *    res - Respuesta del BFF.
 *
 * Returns:
 *
 *    El error listo para lanzar.
 */
export async function parseProblem(res: Response): Promise<ApiError> {
  const type = res.headers.get('content-type') ?? '';
  if (!type.includes('json')) return new ApiError(res.status, `HTTP_${res.status}`, await res.text().catch(() => ''));
  const p = (await res.json().catch(() => ({}))) as Problem;
  // La espera de un 429: el filtro por IP solo la manda en la cabecera (los frenos del dominio, también en el cuerpo).
  const retryAfter = Number(res.headers.get('retry-after'));
  if (typeof p.retryAfterSeconds !== 'number' && Number.isInteger(retryAfter) && retryAfter > 0) p.retryAfterSeconds = retryAfter;
  const fieldErrors: Record<string, string> = {};
  for (const e of p.errors ?? []) fieldErrors[e.field] = e.message;
  if (p.code === 'THEME_INVALID' && p.detail) {
    const m = TOKEN_PATH.exec(p.detail);
    if (m) fieldErrors[m[1]!] = m[2]!.trim();
  }
  return new ApiError(p.status ?? res.status, p.code ?? `HTTP_${res.status}`, p.detail ?? p.title ?? '', fieldErrors, p);
}
