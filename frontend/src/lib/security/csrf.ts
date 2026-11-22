/**
 * File: csrf.ts
 *
 * Defensa CSRF del BFF: los route handlers de mutación llaman a <assertSameOrigin> antes de reenviar al backend.
 */

/**
 * Constant: SAFE
 *
 * Métodos que no se validan (no mutan estado).
 */
const SAFE = new Set(['GET', 'HEAD', 'OPTIONS']);

/**
 * Function: problem
 *
 * Respuesta `application/problem+json` con el mismo formato que el backend (`code` = `CSRF`).
 */
function problem(status: number, code: string, detail: string): Response {
  return new Response(JSON.stringify({ type: 'about:blank', title: code, status, detail, code }), {
    status, headers: { 'content-type': 'application/problem+json' },
  });
}

/**
 * Function: assertSameOrigin
 *
 * Rechaza mutaciones que no vengan del mismo origen (Sec-Fetch-Site, o Origin == Host como respaldo).
 *
 * Con `Sec-Fetch-Site` solo se aceptan `same-origin` y `none` (navegación directa). Sin esa cabecera se exige `Origin` y `Host`,
 * y que el host de `Origin` coincida con `Host` sin distinguir mayúsculas.
 *
 * Parameters:
 *
 *    req - Petición entrante del route handler.
 *
 * Returns:
 *
 *    `null` si pasa (GET/HEAD/OPTIONS siempre pasan), o una respuesta 403 `CSRF` que el handler debe devolver tal cual.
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
