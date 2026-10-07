import { env } from '@/lib/env';
import { applyCookies, clearSessionCookies, readSession, sessionCookies, type TokenResponse } from '@/lib/auth/session';
import { assertSameOrigin } from '@/lib/security/csrf';
import { originOf, postAuth, safeNext } from '../_shared';

export const dynamic = 'force-dynamic';

async function rotate(req: Request): Promise<{ ok: true; tokens: TokenResponse } | { ok: false }> {
  const { refresh } = readSession(req);
  if (!refresh) return { ok: false };
  const upstream = await postAuth(req, 'auth/refresh', { refreshToken: refresh });
  if (!upstream.ok) return { ok: false };
  return { ok: true, tokens: (await upstream.json()) as TokenResponse };
}

export async function POST(req: Request): Promise<Response> {
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const secure = env().COOKIE_SECURE;
  const r = await rotate(req);
  if (!r.ok) return applyCookies(new Response(null, { status: 401 }), clearSessionCookies(secure));
  return applyCookies(new Response(null, { status: 204 }), sessionCookies(r.tokens, 'USER', secure));
}

/** Redirección secuencial desde el proxy (SSR con access caducado): una rotación y vuelta a `next`. */
export async function GET(req: Request): Promise<Response> {
  const url = new URL(req.url);
  const next = safeNext(url.searchParams.get('next'));
  const origin = originOf(req);
  const secure = env().COOKIE_SECURE;
  const r = await rotate(req);
  if (!r.ok) {
    const res = new Response(null, { status: 302, headers: { location: new URL(`/login?next=${encodeURIComponent(next)}`, origin).toString(), 'cache-control': 'no-store' } });
    return applyCookies(res, clearSessionCookies(secure));
  }
  const res = new Response(null, { status: 302, headers: { location: new URL(next, origin).toString(), 'cache-control': 'no-store' } });
  return applyCookies(res, sessionCookies(r.tokens, 'USER', secure));
}
