import { env } from '@/lib/env';
import { applyCookies, clearSessionCookies, readSession, sessionCookies, type TokenResponse } from '@/lib/auth/session';
import { assertSameOrigin } from '@/lib/security/csrf';
import { markRetry } from '@/lib/auth/retry-mark';
import { postAuth, safeNext, upstreamUnavailable } from '../_shared';

export const dynamic = 'force-dynamic';

type Rotation = { kind: 'ok'; tokens: TokenResponse } | { kind: 'invalid' } | { kind: 'unavailable' };

/** `invalid`: el backend rechazó el refresh (400/401/403) o no hay cookie; `unavailable`: 5xx/429/red, no se toca la sesión. */
async function rotate(req: Request): Promise<Rotation> {
  const { refresh } = readSession(req);
  if (!refresh) return { kind: 'invalid' };
  try {
    const upstream = await postAuth(req, 'auth/refresh', { refreshToken: refresh });
    if (upstream.ok) return { kind: 'ok', tokens: (await upstream.json()) as TokenResponse };
    return upstream.status === 400 || upstream.status === 401 || upstream.status === 403 ? { kind: 'invalid' } : { kind: 'unavailable' };
  } catch {
    return { kind: 'unavailable' };
  }
}

export async function POST(req: Request): Promise<Response> {
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const secure = env().COOKIE_SECURE;
  const r = await rotate(req);
  if (r.kind === 'unavailable') return upstreamUnavailable();
  if (r.kind === 'invalid') return applyCookies(new Response(null, { status: 401 }), clearSessionCookies(secure));
  return applyCookies(new Response(null, { status: 204 }), sessionCookies(r.tokens, 'USER', secure));
}

/**
 * Redirección secuencial desde el proxy (SSR con access caducado): una rotación y vuelta a `next` (con `r=1`: si /me
 * sigue dando 401 tras refrescar, `requireSession` cierra la sesión en vez de volver aquí).
 * `Location` relativo: el origen público lo conoce el navegador (req.url refleja el origen interno de Next).
 * Si el backend no está disponible se responde 503 sin tocar cookies (redirigir a `next` haría que el proxy
 * volviera aquí en bucle).
 */
export async function GET(req: Request): Promise<Response> {
  const next = safeNext(new URL(req.url).searchParams.get('next'));
  const secure = env().COOKIE_SECURE;
  const r = await rotate(req);
  if (r.kind === 'unavailable') return upstreamUnavailable();
  if (r.kind === 'invalid') {
    const res = new Response(null, { status: 302, headers: { location: `/login?next=${encodeURIComponent(next)}`, 'cache-control': 'no-store' } });
    return applyCookies(res, clearSessionCookies(secure));
  }
  const res = new Response(null, { status: 302, headers: { location: markRetry(next), 'cache-control': 'no-store' } });
  return applyCookies(res, sessionCookies(r.tokens, 'USER', secure));
}
