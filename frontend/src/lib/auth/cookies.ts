/**
 * File: cookies.ts
 *
 * Names and attributes of the session cookies. Importable on the client (does not read `env()`).
 */

/**
 * Constant: COOKIE
 *
 * Cookie names: `av_at` (access), `av_rt` (refresh), `av_kind` (`USER` or `PLATFORM`), `av_locale` (language) and `av_sso`
 * (SSO flow state).
 */
export const COOKIE = { access: 'av_at', refresh: 'av_rt', kind: 'av_kind', locale: 'av_locale', sso: 'av_sso' } as const;
/**
 * Constant: REFRESH_PATH
 *
 * Path of `av_rt`: it only travels to `/bff/auth/*`, which is why the proxy does not see it (<proxy>).
 */
export const REFRESH_PATH = '/bff/auth';
/**
 * Constants: SSO cookie
 *
 * - SSO_PATH: `av_sso` only travels to the SSO BFF routes; without the __Host- prefix (which requires Path=/).
 * - SSO_MAX_AGE: lifetime of `av_sso` in seconds (600).
 */
export const SSO_PATH = '/bff/sso';
export const SSO_MAX_AGE = 600;

/**
 * Interface: CookieOpts
 *
 * Complete attributes of a cookie ready to serialize (<serializeCookie>).
 */
export interface CookieOpts {
  name: string;
  value: string;
  httpOnly: boolean;
  secure: boolean;
  sameSite: 'lax' | 'strict';
  path: string;
  maxAge: number;
}

/**
 * Function: cookieOptions
 *
 * Options per cookie. `secure` is decided by the caller (env().COOKIE_SECURE) so that this module is importable on the client.
 *
 * Rules: `av_rt` is HttpOnly, SameSite=Strict and Path=/bff/auth; `av_sso` is HttpOnly, Lax and Path=/bff/sso; `av_locale` is readable
 * by JavaScript (not HttpOnly), Lax, Path=/; the rest (access and kind) are HttpOnly, Lax, Path=/.
 *
 * Parameters:
 *
 *    name   - Cookie name (<COOKIE>).
 *    value  - Value.
 *    maxAge - Lifetime in seconds.
 *    secure - `Secure` attribute.
 *
 * Returns:
 *
 *    The attributes (<CookieOpts>).
 */
export function cookieOptions(name: string, value: string, maxAge: number, secure: boolean): CookieOpts {
  switch (name) {
    case COOKIE.refresh:
      return { name, value, httpOnly: true, secure, sameSite: 'strict', path: REFRESH_PATH, maxAge };
    case COOKIE.sso:
      return { name, value, httpOnly: true, secure, sameSite: 'lax', path: SSO_PATH, maxAge };
    case COOKIE.locale:
      return { name, value, httpOnly: false, secure, sameSite: 'lax', path: '/', maxAge };
    default:
      return { name, value, httpOnly: true, secure, sameSite: 'lax', path: '/', maxAge };
  }
}

/**
 * Function: clearCookieOptions
 *
 * The same cookie with an empty value and `maxAge` 0, with the same Path as the original (required for the browser to delete it).
 */
export function clearCookieOptions(name: string, secure: boolean): CookieOpts {
  return { ...cookieOptions(name, '', 0, secure), maxAge: 0 };
}

/**
 * Constants: Durations
 *
 * - THIRTY_DAYS: lifetime of `av_rt` and of the user `av_kind`, in seconds.
 * - ONE_YEAR: one year in seconds.
 */
export const THIRTY_DAYS = 30 * 24 * 3600;
export const ONE_YEAR = 365 * 24 * 3600;
