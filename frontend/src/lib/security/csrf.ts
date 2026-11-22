/**
 * File: csrf.ts
 *
 * CSRF defense of the BFF: the mutation route handlers call <assertSameOrigin> before forwarding to the backend.
 */

/**
 * Constant: SAFE
 *
 * Methods that are not validated (they do not mutate state).
 */
const SAFE = new Set(['GET', 'HEAD', 'OPTIONS']);

/**
 * Function: problem
 *
 * `application/problem+json` response with the same format as the backend (`code` = `CSRF`).
 */
function problem(status: number, code: string, detail: string): Response {
  return new Response(JSON.stringify({ type: 'about:blank', title: code, status, detail, code }), {
    status, headers: { 'content-type': 'application/problem+json' },
  });
}

/**
 * Function: assertSameOrigin
 *
 * Rejects mutations that do not come from the same origin (Sec-Fetch-Site, or Origin == Host as a fallback).
 *
 * With `Sec-Fetch-Site` only `same-origin` and `none` (direct navigation) are accepted. Without that header `Origin` and `Host` are required,
 * and the host of `Origin` must match `Host`, case-insensitively.
 *
 * Parameters:
 *
 *    req - Incoming request of the route handler.
 *
 * Returns:
 *
 *    `null` if it passes (GET/HEAD/OPTIONS always pass), or a 403 `CSRF` response that the handler must return as is.
 */
export function assertSameOrigin(req: Request): Response | null {
  if (SAFE.has(req.method.toUpperCase())) return null;
  const site = req.headers.get('sec-fetch-site');
  if (site) return site === 'same-origin' || site === 'none' ? null : problem(403, 'CSRF', 'Petición rechazada: origen no permitido.');
  const origin = req.headers.get('origin');
  const host = req.headers.get('host');
  if (!origin || !host) return problem(403, 'CSRF', 'Petición rechazada: origen desconocido.');
  try {
    return new URL(origin).host.toLowerCase() === host.toLowerCase() ? null : problem(403, 'CSRF', 'Petición rechazada: origen no permitido.');
  } catch {
    return problem(403, 'CSRF', 'Petición rechazada: origen inválido.');
  }
}
