import { COOKIE, SSO_MAX_AGE, cookieOptions, clearCookieOptions, type CookieOpts } from '@/lib/auth/cookies';

export const PROVIDERS = ['google', 'microsoft'] as const;
export const SSO_ERRORS = ['not_registered', 'suspended', 'pending', 'no_seats', 'linked_elsewhere', 'domain_not_allowed', 'cancelled', 'not_enabled', 'failed'] as const;
export const NO_STORE = { 'cache-control': 'no-store' };
/**
 * Constant: SENSITIVE_HEADERS
 *
 * The return URLs carry the single-use pass: neither the pass nor the path goes out in `Referer`.
 */
export const SENSITIVE_HEADERS = { ...NO_STORE, 'referrer-policy': 'no-referrer' };
const MAX_NEXT = 1024;

export const isProvider = (p: string): p is (typeof PROVIDERS)[number] => (PROVIDERS as readonly string[]).includes(p);

export function redirect(location: string, headers: Record<string, string> = NO_STORE): Response {
  return new Response(null, { status: 302, headers: { location, ...headers } });
}

/**
 * Function: isAllowedReturn
 *
 * Allow-list for the address the central SSO return redirects to: the app scheme with host `sso`, or a web address whose
 * path is `/bff/sso/finish` or `/login`. The web host is not checked: institutions have custom domains that only the
 * backend knows.
 *
 * Parameters:
 *
 *    location  - Address returned by the backend; a relative one is refused.
 *    allowHttp - Also accepts `http:` (development, without `Secure` cookies).
 *    appScheme - Custom scheme of the mobile app, without `:`.
 *
 * Returns:
 *
 *    `true` if it can be followed.
 */
export function isAllowedReturn(location: string, o: { allowHttp: boolean; appScheme: string }): boolean {
  let url: URL;
  try {
    url = new URL(location);
  } catch {
    return false;
  }
  if (url.protocol === `${o.appScheme}:`) return url.host === 'sso';
  if (url.protocol !== 'https:' && !(o.allowHttp && url.protocol === 'http:')) return false;
  return url.pathname === '/bff/sso/finish' || url.pathname === '/login';
}

/**
 * Function: loginError
 *
 * Builds `/login?sso_error=<code>`, keeping `next` (already sanitised) only if it is not the root.
 */
export function loginError(reason: string, next: string): string {
  const code = (SSO_ERRORS as readonly string[]).includes(reason) ? reason : 'failed';
  return `/login?sso_error=${code}${next !== '/' ? `&next=${encodeURIComponent(next)}` : ''}`;
}

/**
 * Function: ssoCookie
 *
 * `av_sso` = `<binding>|<sanitised next>`: the binding is random and has no `|`; `next` stays with the binding and is
 * deleted along with it.
 */
export function ssoCookie(binding: string, next: string, secure: boolean): CookieOpts {
  return cookieOptions(COOKIE.sso, `${binding}|${next.length > MAX_NEXT ? '/' : next}`, SSO_MAX_AGE, secure);
}

export function clearSsoCookie(secure: boolean): CookieOpts {
  return clearCookieOptions(COOKIE.sso, secure);
}

export function parseSsoCookie(raw: string | undefined): { binding: string; next: string } {
  if (!raw) return { binding: '', next: '/' };
  const i = raw.indexOf('|');
  return i < 0 ? { binding: raw, next: '/' } : { binding: raw.slice(0, i), next: raw.slice(i + 1) };
}
