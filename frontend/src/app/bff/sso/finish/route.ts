import { env } from '@/lib/env';
import { applyCookies, parseCookies, sessionCookies, type TokenResponse } from '@/lib/auth/session';
import { COOKIE } from '@/lib/auth/cookies';
import { postAuth, safeNext } from '../../auth/_shared';
import { SENSITIVE_HEADERS, clearSsoCookie, loginError, parseSsoCookie, redirect } from '../_shared';

export const dynamic = 'force-dynamic';

/**
 * Fin en la institución: canjea el pase por la sesión de siempre. Sin cookie `av_sso` el canje se hace igual con vínculo vacío
 * (el backend lo rechaza y quema el pase). `av_sso` se borra en todos los desenlaces.
 */
export async function GET(req: Request): Promise<Response> {
  const secure = env().COOKIE_SECURE;
  const { binding, next: rawNext } = parseSsoCookie(parseCookies(req.headers.get('cookie')).get(COOKIE.sso));
  const next = safeNext(rawNext);
  const pase = new URL(req.url).searchParams.get('pase') ?? '';
  const fail = () => applyCookies(redirect(loginError('failed', next), SENSITIVE_HEADERS), [clearSsoCookie(secure)]);
  if (!pase) return fail();
  let upstream: Response;
  try {
    upstream = await postAuth(req, 'auth/sso/exchange', { pase, binding });
  } catch {
    return fail();
  }
  if (!upstream.ok) return fail();
  const tokens = (await upstream.json().catch(() => null)) as TokenResponse | null;
  if (!tokens?.accessToken) return fail();
  return applyCookies(redirect(next, SENSITIVE_HEADERS), [...sessionCookies(tokens, 'USER', secure), clearSsoCookie(secure)]);
}
