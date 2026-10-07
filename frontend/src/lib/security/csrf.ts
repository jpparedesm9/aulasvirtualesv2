const SAFE = new Set(['GET', 'HEAD', 'OPTIONS']);

function problem(status: number, code: string, detail: string): Response {
  return new Response(JSON.stringify({ type: 'about:blank', title: code, status, detail, code }), {
    status, headers: { 'content-type': 'application/problem+json' },
  });
}

/** Rechaza mutaciones que no vengan del mismo origen (Sec-Fetch-Site, o Origin == Host como respaldo). */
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
