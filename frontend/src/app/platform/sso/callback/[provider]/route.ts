import { env } from '@/lib/env';
import { postAuth } from '../../../../bff/auth/_shared';
import { isAllowedReturn, isProvider, redirect, SENSITIVE_HEADERS } from '../../../../bff/sso/_shared';

export const dynamic = 'force-dynamic';

/**
 * Function: GET
 *
 * Central return from the provider, on the main domain. Forwards code/state/error to the backend (<postAuth>: without the
 * browser's cookies or Authorization, with X-Proxy-Token and the real IP for the per-visitor limit) and goes to the address
 * it returns, only if <isAllowedReturn> accepts it. It sets no cookies: the main domain never holds anyone's session.
 *
 * Parameters:
 *
 *    req - Request coming back from the provider.
 *    ctx - Provider segment of the path.
 *
 * Returns:
 *
 *    A redirect to the returned address, or to `/?sso_error=failed` on any failure or refused address.
 */
export async function GET(req: Request, ctx: { params: Promise<{ provider: string }> }): Promise<Response> {
  const { provider } = await ctx.params;
  const failed = () => redirect('/?sso_error=failed', SENSITIVE_HEADERS);
  if (!isProvider(provider)) return failed();
  const q = new URL(req.url).searchParams;
  try {
    const upstream = await postAuth(req, 'public/sso/callback', { provider, code: q.get('code'), state: q.get('state') ?? '', error: q.get('error') });
    if (!upstream.ok) return failed();
    const body = (await upstream.json().catch(() => null)) as { redirect?: string | null } | null;
    const to = body?.redirect;
    const e = env();
    return to && isAllowedReturn(to, { allowHttp: !e.COOKIE_SECURE, appScheme: e.SSO_APP_RETURN_SCHEME }) ? redirect(to, SENSITIVE_HEADERS) : failed();
  } catch {
    return failed();
  }
}
