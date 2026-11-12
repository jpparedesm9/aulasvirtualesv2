import { COOKIE, SSO_MAX_AGE, cookieOptions, clearCookieOptions, type CookieOpts } from '@/lib/auth/cookies';

export const PROVIDERS = ['google', 'microsoft'] as const;
export const SSO_ERRORS = ['not_registered', 'suspended', 'pending', 'no_seats', 'linked_elsewhere', 'domain_not_allowed', 'cancelled', 'not_enabled', 'failed'] as const;
export const NO_STORE = { 'cache-control': 'no-store' };
/** Las URLs de regreso llevan el pase de un solo uso: ni el pase ni la ruta salen en `Referer`. */
export const SENSITIVE_HEADERS = { ...NO_STORE, 'referrer-policy': 'no-referrer' };
const MAX_NEXT = 1024;

export const isProvider = (p: string): p is (typeof PROVIDERS)[number] => (PROVIDERS as readonly string[]).includes(p);

export function redirect(location: string, headers: Record<string, string> = NO_STORE): Response {
  return new Response(null, { status: 302, headers: { location, ...headers } });
}

/** `/login?sso_error=<código>` conservando `next` (ya saneado) solo si no es la raíz. */
export function loginError(reason: string, next: string): string {
  const code = (SSO_ERRORS as readonly string[]).includes(reason) ? reason : 'failed';
  return `/login?sso_error=${code}${next !== '/' ? `&next=${encodeURIComponent(next)}` : ''}`;
}

/** `av_sso` = `<vínculo>|<next saneado>`: el vínculo es aleatorio sin `|`; `next` queda con el vínculo y se borra junto con él. */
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
