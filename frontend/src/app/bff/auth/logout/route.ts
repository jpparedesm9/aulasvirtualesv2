import { env } from '@/lib/env';
import { applyCookies, clearSessionCookies, readSession } from '@/lib/auth/session';
import { assertSameOrigin } from '@/lib/security/csrf';
import { postAuth, safeNext } from '../_shared';

export const dynamic = 'force-dynamic';

export async function POST(req: Request): Promise<Response> {
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const { refresh } = readSession(req);
  if (refresh) await postAuth(req, 'auth/logout', { refreshToken: refresh }).catch(() => undefined);
  return applyCookies(new Response(null, { status: 204 }), clearSessionCookies(env().COOKIE_SECURE));
}

/**
 * Cierre de sesión por navegación (la usa `requireSession` cuando refrescar no arregla un 401 de /me): solo borra cookies y
 * redirige a /login?next=, sin tocar al backend, por lo que no necesita comprobación CSRF (un tercero solo podría
 * cerrarte la sesión local, y SameSite=Lax ya impide que lo haga con cookies en peticiones cruzadas de subrecurso).
 */
export function GET(req: Request): Response {
  const next = safeNext(new URL(req.url).searchParams.get('next'));
  const res = new Response(null, { status: 302, headers: { location: `/login?next=${encodeURIComponent(next)}`, 'cache-control': 'no-store' } });
  return applyCookies(res, clearSessionCookies(env().COOKIE_SECURE));
}
