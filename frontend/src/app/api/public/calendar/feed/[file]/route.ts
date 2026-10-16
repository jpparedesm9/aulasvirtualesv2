import { env } from '@/lib/env';
import { accessHeaders } from '@/lib/bff/access';
import { buildUpstreamRequest } from '@/lib/bff/upstream';
import { hostOf, upstreamUnavailable } from '@/app/bff/auth/_shared';

export const dynamic = 'force-dynamic';

type Ctx = { params: Promise<{ file: string }> };

/**
 * Feed de suscripción del calendario (`https://<institución>/api/public/calendar/feed/<token>.ics`): el token es la credencial.
 * Reenvía el GET al backend con el host y el token de proxy, sin sesión: `buildUpstreamRequest` solo copia cabeceras de una lista
 * blanca (nunca `cookie` ni `authorization`) y aquí no se le pasa token de acceso. Devuelve estado, cuerpo, `Content-Type` y
 * `Cache-Control` y nada más (ninguna `Set-Cookie`). No registra nada: la URL lleva el token.
 */
export async function GET(req: Request, ctx: Ctx): Promise<Response> {
  const { file } = await ctx.params;
  const e = env();
  const upstreamReq = buildUpstreamRequest(req, `public/calendar/feed/${encodeURIComponent(file)}`, {
    apiBaseUrl: e.API_BASE_URL, host: hostOf(req), proxyToken: e.BFF_PROXY_TOKEN, ipHeader: e.CLIENT_IP_HEADER,
    extraHeaders: { ...accessHeaders(e), Accept: 'text/calendar, application/problem+json;q=0.9, */*;q=0.1' },
  });
  try {
    const upstream = await fetch(upstreamReq);
    const headers = new Headers();
    for (const name of ['content-type', 'cache-control']) {
      const v = upstream.headers.get(name);
      if (v) headers.set(name, v);
    }
    const empty = upstream.status === 204 || upstream.status === 205 || upstream.status === 304;
    return new Response(empty ? null : upstream.body, { status: upstream.status, headers });
  } catch {
    return upstreamUnavailable(502);
  }
}
