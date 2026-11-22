/**
 * Type: AppMode
 *
 * Modo de despliegue (`APP_MODE`): `all`, `public` o `admin`.
 */
export type AppMode = 'all' | 'public' | 'admin';

/**
 * Function: platformAccessHref
 *
 * Destino del enlace «Acceso de plataforma» de la landing, o null si no debe mostrarse.
 * ADMIN_URL válido (https:// o http://localhost) gana; en modo public sin ADMIN_URL se oculta; en el resto, /login.
 *
 * Parameters:
 *
 *    mode     - Modo de despliegue.
 *    adminUrl - Valor de `ADMIN_URL` (se recorta con trim).
 *
 * Returns:
 *
 *    La URL del portal admin, `/login`, o `null` si debe ocultarse.
 */
function isLocalhostUrl(url: string): boolean {
  try {
    const parsed = new URL(url);
    return parsed.protocol === 'http:' && parsed.hostname === 'localhost';
  } catch {
    return false;
  }
}

export function platformAccessHref(mode: AppMode, adminUrl: string): string | null {
  const url = adminUrl.trim();
  if (url.startsWith('https://') || isLocalhostUrl(url)) return url;
  return mode === 'public' ? null : '/login';
}
