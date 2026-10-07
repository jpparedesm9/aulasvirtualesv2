import { env } from '@/lib/env';
import { applyCookies, clearSessionCookies, readSession, sessionCookies, type TokenResponse } from '@/lib/auth/session';
import { assertSameOrigin } from '@/lib/security/csrf';
import { hasBounceMark, hasRetryMark, markBounce, markRetry, stripBounceMark, stripMarks } from '@/lib/auth/retry-mark';
import { postAuth, safeNext, upstreamUnavailable } from '../_shared';

export const dynamic = 'force-dynamic';

type Rotation = { kind: 'ok'; tokens: TokenResponse } | { kind: 'missing' } | { kind: 'invalid' } | { kind: 'unavailable' };

/**
 * `missing`: no llegó `av_rt` (p. ej. navegación iniciada desde otro sitio: la cookie es Strict); `invalid`: el backend rechazó
 * el refresh (400/401/403); `unavailable`: 5xx/429/red, no se toca la sesión.
 */
async function rotate(req: Request): Promise<Rotation> {
  const { refresh } = readSession(req);
  if (!refresh) return { kind: 'missing' };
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
  if (r.kind !== 'ok') return applyCookies(new Response(null, { status: 401 }), clearSessionCookies(secure));
  return applyCookies(new Response(null, { status: 204 }), sessionCookies(r.tokens, 'USER', secure));
}

const NO_STORE = { 'cache-control': 'no-store' };
const redirectTo = (location: string) => new Response(null, { status: 302, headers: { location, ...NO_STORE } });
const escapeAttr = (s: string) => s.replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;').replace(/>/g, '&gt;');

/**
 * Nueva navegación same-site hacia `target`. Un 302 no sirve: una cadena de redirecciones iniciada desde otro sitio sigue
 * siendo cross-site y el navegador seguiría omitiendo la cookie Strict; una navegación lanzada por esta página (meta refresh) sí es same-site.
 */
function bounceTo(target: string): Response {
  const url = escapeAttr(target);
  const html = `<!doctype html><html><head><meta charset="utf-8"><meta name="robots" content="noindex"><meta http-equiv="refresh" content="0;url=${url}"><title>…</title></head><body><a href="${url}">Continuar</a></body></html>`;
  return new Response(html, { status: 200, headers: { 'content-type': 'text/html; charset=utf-8', ...NO_STORE } });
}

/**
 * Redirección secuencial desde el proxy o `requireSession`: una rotación y vuelta a `next`.
 * `Location` relativo: el origen público lo conoce el navegador (req.url refleja el origen interno de Next).
 *  - Éxito: vuelve a `next` sin `b` (conserva un `r=1` de ida: lo pone `requireSession` para cortar el bucle refresh → /me 401).
 *  - Sin `av_rt` (enlace externo, cookie Strict): primer intento → rebote same-site a `next?b=1` SIN tocar cookies; con `b=1` y aún
 *    sin cookie → limpia y /login.
 *  - TOKEN_INVALID con `av_rt` presente: puede haber perdido contra un refresh paralelo que ya dejó cookies nuevas, así que no se
 *    limpia nada: primera vez → vuelve a `next?r=1`; con `r=1` (y el proxy/`requireSession` ya cerraron el bucle) → limpia y /login.
 *  - Backend caído: 503 sin tocar cookies (redirigir a `next` haría que el proxy volviera aquí en bucle).
 */
export async function GET(req: Request): Promise<Response> {
  const next = safeNext(new URL(req.url).searchParams.get('next'));
  const secure = env().COOKIE_SECURE;
  const toLoginClearing = () => applyCookies(redirectTo(`/login?next=${encodeURIComponent(stripMarks(next))}`), clearSessionCookies(secure));
  const r = await rotate(req);
  if (r.kind === 'unavailable') return upstreamUnavailable();
  if (r.kind === 'missing') return hasBounceMark(next) ? toLoginClearing() : bounceTo(markBounce(next));
  if (r.kind === 'invalid') return hasRetryMark(next) ? toLoginClearing() : redirectTo(markRetry(next));
  // Se quita solo `b`: un `r=1` de ida (lo pone `requireSession`) debe sobrevivir para que un /me 401 posterior cierre sesión en vez de volver a refrescar.
  return applyCookies(redirectTo(stripBounceMark(next)), sessionCookies(r.tokens, 'USER', secure));
}
