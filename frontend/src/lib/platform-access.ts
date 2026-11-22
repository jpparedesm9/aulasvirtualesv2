/**
 * Type: AppMode
 *
 * Deployment mode (`APP_MODE`): `all`, `public` or `admin`.
 */
export type AppMode = 'all' | 'public' | 'admin';

/**
 * Function: isLocalhostUrl
 *
 * Whether the URL is a plain `http://localhost` one. The URL is parsed rather than prefix-matched, so hosts such as
 * `localhost.evil.com` or `localhost@evil.com` do not pass.
 *
 * Parameters:
 *
 *    url - Candidate URL.
 *
 * Returns:
 *
 *    `true` only for the `http:` protocol with the exact host `localhost`.
 */
function isLocalhostUrl(url: string): boolean {
  try {
    const parsed = new URL(url);
    return parsed.protocol === 'http:' && parsed.hostname === 'localhost';
  } catch {
    return false;
  }
}

/**
 * Function: platformAccessHref
 *
 * Destination of the «Acceso de plataforma» link on the landing page, or null if it must not be shown.
 * A valid ADMIN_URL (https:// or http://localhost) wins; in public mode without ADMIN_URL it is hidden; otherwise, /login.
 *
 * Parameters:
 *
 *    mode     - Deployment mode.
 *    adminUrl - Value of `ADMIN_URL` (trimmed).
 *
 * Returns:
 *
 *    The admin portal URL, `/login`, or `null` if it must be hidden.
 */
export function platformAccessHref(mode: AppMode, adminUrl: string): string | null {
  const url = adminUrl.trim();
  if (url.startsWith('https://') || isLocalhostUrl(url)) return url;
  return mode === 'public' ? null : '/login';
}
