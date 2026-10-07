import { COOKIE, THIRTY_DAYS, clearCookieOptions, cookieOptions, type CookieOpts } from './cookies';

export interface SessionCookies { access: string | null; refresh: string | null; kind: 'USER' | 'PLATFORM' | null }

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

export function readSession(req: Request): SessionCookies {
  const c = parseCookies(req.headers.get('cookie'));
  const kind = c.get(COOKIE.kind);
  return { access: c.get(COOKIE.access) ?? null, refresh: c.get(COOKIE.refresh) ?? null, kind: kind === 'USER' || kind === 'PLATFORM' ? kind : null };
}

export interface TokenResponse { accessToken: string; refreshToken: string | null; tokenType: string; expiresIn: number }

/** Cookies tras login/refresh. Plataforma: sin refresh. */
export function sessionCookies(t: TokenResponse, kind: 'USER' | 'PLATFORM', secure: boolean): CookieOpts[] {
  const out = [
    cookieOptions(COOKIE.access, t.accessToken, t.expiresIn, secure),
    cookieOptions(COOKIE.kind, kind, kind === 'PLATFORM' ? t.expiresIn : THIRTY_DAYS, secure),
  ];
  if (t.refreshToken) out.push(cookieOptions(COOKIE.refresh, t.refreshToken, THIRTY_DAYS, secure));
  return out;
}

export function clearSessionCookies(secure: boolean): CookieOpts[] {
  return [clearCookieOptions(COOKIE.access, secure), clearCookieOptions(COOKIE.refresh, secure), clearCookieOptions(COOKIE.kind, secure)];
}

export function serializeCookie(o: CookieOpts): string {
  const parts = [`${o.name}=${encodeURIComponent(o.value)}`, `Path=${o.path}`, `Max-Age=${o.maxAge}`, `SameSite=${o.sameSite === 'strict' ? 'Strict' : 'Lax'}`];
  if (o.httpOnly) parts.push('HttpOnly');
  if (o.secure) parts.push('Secure');
  return parts.join('; ');
}

export function applyCookies(res: Response, cookies: CookieOpts[]): Response {
  for (const c of cookies) res.headers.append('Set-Cookie', serializeCookie(c));
  return res;
}
