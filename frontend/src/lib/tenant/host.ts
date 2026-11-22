/**
 * Function: normalizeHost
 *
 * Normaliza un valor de Host: minúsculas, sin puerto, sin punto final; IPv6 entre corchetes → literal.
 * Con una lista separada por comas (cabecera repetida) usa solo el primer valor. Es la clave de institución: el mismo valor viaja
 * al backend como `X-Forwarded-Host` (ver <fetchBackend>).
 *
 * Parameters:
 *
 *    raw - Valor crudo de la cabecera Host.
 *
 * Returns:
 *
 *    El host normalizado, o `''` si no hay valor o un IPv6 está mal formado.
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
 * Decide si el host pertenece al dominio de plataforma (consola y landing) y no a una institución: el dominio base, su `www.`, y
 * los literales de desarrollo `localhost`, `127.0.0.1` y `::1`. Cualquier otro host es una institución.
 *
 * Parameters:
 *
 *    host       - Host ya normalizado (<normalizeHost>).
 *    baseDomain - Valor de `APP_BASE_DOMAIN`.
 *
 * Returns:
 *
 *    `true` si es plataforma.
 */
export function isPlatformHost(host: string, baseDomain: string): boolean {
  const base = baseDomain.toLowerCase();
  return host === base || host === `www.${base}` || host === 'localhost' || host === '127.0.0.1' || host === '::1';
}
