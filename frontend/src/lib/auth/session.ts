import { COOKIE, THIRTY_DAYS, clearCookieOptions, cookieOptions, type CookieOpts } from './cookies';

/**
 * File: session.ts
 *
 * Lectura, creación y serialización de las cookies de sesión (`av_at`, `av_rt`, `av_kind`). Sin dependencias de servidor: lo usan
 * el proxy y los route handlers del BFF.
 */

/**
 * Interface: SessionCookies
 *
 * Cookies de sesión leídas de una petición; `kind` es `null` si falta o no es `USER`/`PLATFORM`.
 */
export interface SessionCookies { access: string | null; refresh: string | null; kind: 'USER' | 'PLATFORM' | null }

/**
 * Function: parseCookies
 *
 * Analiza la cabecera `Cookie`. Si un nombre se repite gana el primero; un valor mal codificado se deja en crudo (nunca lanza).
 *
 * Parameters:
 *
 *    header - Valor de `Cookie` o `null`.
 *
 * Returns:
 *
 *    Mapa nombre → valor.
 */
export function parseCookies(header: string | null): Map<string, string> {
  const map = new Map<string, string>();
  if (!header) return map;
  for (const part of header.split(';')) {
    const i = part.indexOf('=');
    if (i < 0) continue;
    const raw = part.slice(i + 1).trim();
    let value = raw;
    try { value = decodeURIComponent(raw); } catch { /* cookie malformada: se usa en crudo, nunca lanza */ }
    const name = part.slice(0, i).trim();
    if (!map.has(name)) map.set(name, value);
  }
  return map;
}

/**
 * Function: readSession
 *
 * Extrae las cookies de sesión de una petición (<SessionCookies>).
 */
export function readSession(req: Request): SessionCookies {
  const c = parseCookies(req.headers.get('cookie'));
  const kind = c.get(COOKIE.kind);
  return { access: c.get(COOKIE.access) ?? null, refresh: c.get(COOKIE.refresh) ?? null, kind: kind === 'USER' || kind === 'PLATFORM' ? kind : null };
}

/**
 * Interface: TokenResponse
 *
 * Respuesta de login/refresh del backend; `refreshToken` es `null` para plataforma.
 */
export interface TokenResponse { accessToken: string; refreshToken: string | null; tokenType: string; expiresIn: number }

/**
 * Function: sessionCookies
 *
 * Cookies tras login/refresh. Plataforma: sin refresh.
 *
 * `av_at` vive `expiresIn` segundos; `av_kind` vive 30 días para un usuario y lo mismo que el access para plataforma; `av_rt` vive
 * 30 días y solo se emite si hay `refreshToken`.
 *
 * Parameters:
 *
 *    t      - Tokens del backend.
 *    kind   - Tipo de sesión.
 *    secure - Atributo `Secure` (`COOKIE_SECURE`).
 *
 * Returns:
 *
 *    Lista de <CookieOpts> para <applyCookies>.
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
 * Expira `av_at`, `av_rt` y `av_kind` (no toca `av_locale` ni `av_sso`).
 */
export function clearSessionCookies(secure: boolean): CookieOpts[] {
  return [clearCookieOptions(COOKIE.access, secure), clearCookieOptions(COOKIE.refresh, secure), clearCookieOptions(COOKIE.kind, secure)];
}

/**
 * Function: serializeCookie
 *
 * Valor de `Set-Cookie`: nombre y valor codificados, `Path`, `Max-Age`, `SameSite`, y `HttpOnly`/`Secure` según los atributos.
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
 * Añade un `Set-Cookie` por cookie a la respuesta y la devuelve.
 */
export function applyCookies(res: Response, cookies: CookieOpts[]): Response {
  for (const c of cookies) res.headers.append('Set-Cookie', serializeCookie(c));
  return res;
}
