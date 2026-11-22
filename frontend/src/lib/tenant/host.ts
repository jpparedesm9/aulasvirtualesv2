/**
 * Function: normalizeHost
 *
 * Normalizes a Host value: lowercase, no port, no trailing dot; IPv6 in brackets → literal.
 * With a comma-separated list (repeated header) it uses only the first value. It is the institution key: the same value travels
 * to the backend as `X-Forwarded-Host` (see <fetchBackend>).
 *
 * Parameters:
 *
 *    raw - Raw value of the Host header.
 *
 * Returns:
 *
 *    The normalized host, or `''` if there is no value or an IPv6 is malformed.
 */
export function normalizeHost(raw: string | null | undefined): string {
  if (!raw) return '';
  let h = raw.split(',')[0]!.trim().toLowerCase();
  if (h.startsWith('[')) {
    const end = h.indexOf(']');
    return end > 0 ? h.slice(1, end) : '';
  }
  const colon = h.indexOf(':');
  if (colon >= 0) h = h.slice(0, colon);
  while (h.endsWith('.')) h = h.slice(0, -1);
  return h;
}

/**
 * Function: isPlatformHost
 *
 * Decides whether the host belongs to the platform domain (console and landing) and not to an institution: the base domain, its `www.`, and
 * the development literals `localhost`, `127.0.0.1` and `::1`. Any other host is an institution.
 *
 * Parameters:
 *
 *    host       - Already normalized host (<normalizeHost>).
 *    baseDomain - Value of `APP_BASE_DOMAIN`.
 *
 * Returns:
 *
 *    `true` if it is the platform.
 */
export function isPlatformHost(host: string, baseDomain: string): boolean {
  const base = baseDomain.toLowerCase();
  return host === base || host === `www.${base}` || host === 'localhost' || host === '127.0.0.1' || host === '::1';
}
