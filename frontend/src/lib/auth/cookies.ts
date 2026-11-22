/**
 * File: cookies.ts
 *
 * Nombres y atributos de las cookies de sesión. Importable en cliente (no lee `env()`).
 */

/**
 * Constant: COOKIE
 *
 * Nombres de cookie: `av_at` (access), `av_rt` (refresh), `av_kind` (`USER` o `PLATFORM`), `av_locale` (idioma) y `av_sso`
 * (estado del flujo SSO).
 */
export const COOKIE = { access: 'av_at', refresh: 'av_rt', kind: 'av_kind', locale: 'av_locale', sso: 'av_sso' } as const;
/**
 * Constant: REFRESH_PATH
 *
 * Path de `av_rt`: solo viaja a `/bff/auth/*`, por eso el proxy no la ve (<proxy>).
 */
export const REFRESH_PATH = '/bff/auth';
/**
 * Constants: Cookie SSO
 *
 * - SSO_PATH: `av_sso` solo viaja a las rutas del BFF de SSO; sin prefijo __Host- (exige Path=/).
 * - SSO_MAX_AGE: vida de `av_sso` en segundos (600).
 */
export const SSO_PATH = '/bff/sso';
export const SSO_MAX_AGE = 600;

/**
 * Interface: CookieOpts
 *
 * Atributos completos de una cookie lista para serializar (<serializeCookie>).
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
 * Opciones por cookie. `secure` lo decide quien llama (env().COOKIE_SECURE) para que este módulo sea importable en cliente.
 *
 * Reglas: `av_rt` es HttpOnly, SameSite=Strict y Path=/bff/auth; `av_sso` es HttpOnly, Lax y Path=/bff/sso; `av_locale` es legible
 * por JavaScript (no HttpOnly), Lax, Path=/; el resto (access y kind) es HttpOnly, Lax, Path=/.
 *
 * Parameters:
 *
 *    name   - Nombre de cookie (<COOKIE>).
 *    value  - Valor.
 *    maxAge - Vida en segundos.
 *    secure - Atributo `Secure`.
 *
 * Returns:
 *
 *    Los atributos (<CookieOpts>).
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
 * Misma cookie con valor vacío y `maxAge` 0, con el mismo Path que la original (necesario para que el navegador la borre).
 */
export function clearCookieOptions(name: string, secure: boolean): CookieOpts {
  return { ...cookieOptions(name, '', 0, secure), maxAge: 0 };
}

/**
 * Constants: Duraciones
 *
 * - THIRTY_DAYS: vida de `av_rt` y de `av_kind` de usuario, en segundos.
 * - ONE_YEAR: un año en segundos.
 */
export const THIRTY_DAYS = 30 * 24 * 3600;
export const ONE_YEAR = 365 * 24 * 3600;
