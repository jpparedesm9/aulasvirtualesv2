import { postAuth } from '../../../../bff/auth/_shared';
import { isProvider, redirect, SENSITIVE_HEADERS } from '../../../../bff/sso/_shared';

export const dynamic = 'force-dynamic';

/**
 * Regreso central del proveedor, en el dominio principal. Reenvía code/state/error al backend (postAuth: sin cookies ni
 * Authorization del navegador, con X-Proxy-Token y la IP real para el límite por visitante) y va a la dirección que devuelve.
 * No fija cookies: el dominio principal nunca tiene la sesión de nadie.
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
    return body?.redirect ? redirect(body.redirect, SENSITIVE_HEADERS) : failed();
  } catch {
    return failed();
  }
}
