/**
 * Function: accessHeaders
 *
 * Headers of the Cloudflare Access service token (only the admin Worker defines them; the public one has no token → empty object).
 *
 * Parameters:
 *
 *    e - Variables `CF_ACCESS_CLIENT_ID` and `CF_ACCESS_CLIENT_SECRET`.
 *
 * Returns:
 *
 *    `CF-Access-Client-Id` and `CF-Access-Client-Secret`, or `{}` if either is missing.
 */
export function accessHeaders(e: { CF_ACCESS_CLIENT_ID: string; CF_ACCESS_CLIENT_SECRET: string }): Record<string, string> {
  if (!e.CF_ACCESS_CLIENT_ID || !e.CF_ACCESS_CLIENT_SECRET) return {};
  return { 'CF-Access-Client-Id': e.CF_ACCESS_CLIENT_ID, 'CF-Access-Client-Secret': e.CF_ACCESS_CLIENT_SECRET };
}
