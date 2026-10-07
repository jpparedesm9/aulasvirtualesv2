/** Cabeceras del service token de Cloudflare Access (solo el Worker admin las define; en el público no hay token → objeto vacío). */
export function accessHeaders(e: { CF_ACCESS_CLIENT_ID: string; CF_ACCESS_CLIENT_SECRET: string }): Record<string, string> {
  if (!e.CF_ACCESS_CLIENT_ID || !e.CF_ACCESS_CLIENT_SECRET) return {};
  return { 'CF-Access-Client-Id': e.CF_ACCESS_CLIENT_ID, 'CF-Access-Client-Secret': e.CF_ACCESS_CLIENT_SECRET };
}
