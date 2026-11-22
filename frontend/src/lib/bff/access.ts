/**
 * Function: accessHeaders
 *
 * Cabeceras del service token de Cloudflare Access (solo el Worker admin las define; en el público no hay token → objeto vacío).
 *
 * Parameters:
 *
 *    e - Variables `CF_ACCESS_CLIENT_ID` y `CF_ACCESS_CLIENT_SECRET`.
 *
 * Returns:
 *
 *    `CF-Access-Client-Id` y `CF-Access-Client-Secret`, o `{}` si falta alguna de las dos.
 */
export function accessHeaders(e: { CF_ACCESS_CLIENT_ID: string; CF_ACCESS_CLIENT_SECRET: string }): Record<string, string> {
  if (!e.CF_ACCESS_CLIENT_ID || !e.CF_ACCESS_CLIENT_SECRET) return {};
  return { 'CF-Access-Client-Id': e.CF_ACCESS_CLIENT_ID, 'CF-Access-Client-Secret': e.CF_ACCESS_CLIENT_SECRET };
}
