export const COOKIE = { access: 'av_at', refresh: 'av_rt', kind: 'av_kind', locale: 'av_locale' } as const;
export const REFRESH_PATH = '/bff/auth';

export interface CookieOpts {
  name: string;
  value: string;
  httpOnly: boolean;
  secure: boolean;
  sameSite: 'lax' | 'strict';
  path: string;
  maxAge: number;
}

/** Opciones por cookie. `secure` lo decide quien llama (env().COOKIE_SECURE) para que este módulo sea importable en cliente. */
export function cookieOptions(name: string, value: string, maxAge: number, secure: boolean): CookieOpts {
  switch (name) {
    case COOKIE.refresh:
      return { name, value, httpOnly: true, secure, sameSite: 'strict', path: REFRESH_PATH, maxAge };
    case COOKIE.locale:
      return { name, value, httpOnly: false, secure, sameSite: 'lax', path: '/', maxAge };
    default:
      return { name, value, httpOnly: true, secure, sameSite: 'lax', path: '/', maxAge };
  }
}

export function clearCookieOptions(name: string, secure: boolean): CookieOpts {
  return { ...cookieOptions(name, '', 0, secure), maxAge: 0 };
}

export const THIRTY_DAYS = 30 * 24 * 3600;
export const ONE_YEAR = 365 * 24 * 3600;
