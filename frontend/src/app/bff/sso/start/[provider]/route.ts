import { env } from '@/lib/env';
import { applyCookies } from '@/lib/auth/session';
import { postAuth, safeNext } from '../../../auth/_shared';
import { isProvider, loginError, redirect, ssoCookie } from '../../_shared';

export const dynamic = 'force-dynamic';

/** Inicio en la institución: el backend crea el flujo; aquí se guarda el vínculo del navegador y se va al proveedor. */
export async function GET(req: Request, ctx: { params: Promise<{ provider: string }> }): Promise<Response> {
  const { provider } = await ctx.params;
  const next = safeNext(new URL(req.url).searchParams.get('next'));
  if (!isProvider(provider)) return redirect(loginError('not_enabled', next));
  let upstream: Response;
  try {
    upstream = await postAuth(req, 'auth/sso/start', { provider, next });
  } catch {
    return redirect(loginError('failed', next));
  }
  if (upstream.status === 422) {
    const problem = (await upstream.json().catch(() => null)) as { errors?: { reason?: string }[] } | null;
    return redirect(loginError(problem?.errors?.[0]?.reason ?? 'failed', next));
  }
  if (!upstream.ok) return redirect(loginError('failed', next));
  const body = (await upstream.json().catch(() => null)) as { authorizationUrl?: string; binding?: string } | null;
  if (!body?.authorizationUrl || !body.binding) return redirect(loginError('failed', next));
  return applyCookies(redirect(body.authorizationUrl), [ssoCookie(body.binding, next, env().COOKIE_SECURE)]);
}
