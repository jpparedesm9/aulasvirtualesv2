import { COOKIE, THIRTY_DAYS, clearCookieOptions, cookieOptions, type CookieOpts } from './cookies';

/**
 * File: session.ts
 *
 * Reading, creation and serialization of the session cookies (`av_at`, `av_rt`, `av_kind`). Free of server dependencies: used by
 * the proxy and the BFF route handlers.
 */

/**
 * Interface: SessionCookies
 *
 * Session cookies read from a request; `kind` is `null` if it is missing or is not `USER`/`PLATFORM`.
 */
export interface SessionCookies { access: string | null; refresh: string | null; kind: 'USER' | 'PLATFORM' | null }

/**
 * Function: parseCookies
 *
 * Parses the `Cookie` header. If a name repeats the first one wins; a badly encoded value is left raw (never throws).
 *
 * Parameters:
 *
 *    header - Value of `Cookie` or `null`.
 *
 * Returns:
 *
 *    Name → value map.
 */
export function parseCookies(header: string | null): Map<string, string> {
  const map = new Map<string, string>();
  if (!header) return map;
  for (const part of header.split(';')) {
    const i = part.indexOf('=');
    if (i < 0) continue;
    const raw = part.slice(i + 1).trim();
    let value = raw;
    try { value = decodeURIComponent(raw); } catch { /* malformed cookie: used raw, never throws */ }
    const name = part.slice(0, i).trim();
    if (!map.has(name)) map.set(name, value);
  }
  return map;
}

/**
 * Function: readSession
 *
 * Extracts the session cookies from a request (<SessionCookies>).
 */
export function readSession(req: Request): SessionCookies {
  const c = parseCookies(req.headers.get('cookie'));
  const kind = c.get(COOKIE.kind);
  return { access: c.get(COOKIE.access) ?? null, refresh: c.get(COOKIE.refresh) ?? null, kind: kind === 'USER' || kind === 'PLATFORM' ? kind : null };
}

/**
 * Interface: TokenResponse
 *
 * Login/refresh response from the backend; `refreshToken` is `null` for platform.
 */
export interface TokenResponse { accessToken: string; refreshToken: string | null; tokenType: string; expiresIn: number }

/**
 * Function: sessionCookies
 *
 * Cookies after login/refresh. Platform: no refresh.
 *
 * `av_at` lives `expiresIn` seconds; `av_kind` lives 30 days for a user and the same as the access for platform; `av_rt` lives
 * 30 days and is only issued if there is a `refreshToken`.
 *
 * Parameters:
 *
 *    t      - Backend tokens.
 *    kind   - Session type.
 *    secure - `Secure` attribute (`COOKIE_SECURE`).
 *
 * Returns:
 *
 *    List of <CookieOpts> for <applyCookies>.
 */
export function sessionCookies(t: TokenResponse, kind: 'USER' | 'PLATFORM', secure: boolean): CookieOpts[] {
  const out = [
    cookieOptions(COOKIE.access, t.accessToken, t.expiresIn, secure),
    cookieOptions(COOKIE.kind, kind, kind === 'PLATFORM' ? t.expiresIn : THIRTY_DAYS, secure),
  ];
  if (t.refreshToken) out.push(cookieOptions(COOKIE.refresh, t.refreshToken, THIRTY_DAYS, secure));
  return out;
}

/**
 * Function: clearSessionCookies
 *
 * Expires `av_at`, `av_rt` and `av_kind` (it does not touch `av_locale` or `av_sso`).
 */
export function clearSessionCookies(secure: boolean): CookieOpts[] {
  return [clearCookieOptions(COOKIE.access, secure), clearCookieOptions(COOKIE.refresh, secure), clearCookieOptions(COOKIE.kind, secure)];
}

/**
 * Function: serializeCookie
 *
 * `Set-Cookie` value: encoded name and value, `Path`, `Max-Age`, `SameSite`, and `HttpOnly`/`Secure` according to the attributes.
 */
export function serializeCookie(o: CookieOpts): string {
  const parts = [`${o.name}=${encodeURIComponent(o.value)}`, `Path=${o.path}`, `Max-Age=${o.maxAge}`, `SameSite=${o.sameSite === 'strict' ? 'Strict' : 'Lax'}`];
  if (o.httpOnly) parts.push('HttpOnly');
  if (o.secure) parts.push('Secure');
  return parts.join('; ');
}

/**
 * Function: applyCookies
 *
 * Adds one `Set-Cookie` per cookie to the response and returns it.
 */
export function applyCookies(res: Response, cookies: CookieOpts[]): Response {
  for (const c of cookies) res.headers.append('Set-Cookie', serializeCookie(c));
  return res;
}
